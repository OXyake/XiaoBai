"""Host-only deployment regression; every subprocess is intercepted in-process."""
import contextlib
import importlib.util
import io
import json
from pathlib import Path
import shlex
import stat
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import zipfile

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'device/tests/release_modules.py'
SPEC = importlib.util.spec_from_file_location('release_modules_host_test', SOURCE)
DEPLOY = importlib.util.module_from_spec(SPEC)
# Make import-time execution an immediate test failure, not a device operation.
with patch('subprocess.run', side_effect=AssertionError('External process at import')):
    SPEC.loader.exec_module(DEPLOY)

CERT = 'a' * 64
PLAYER, HARDWARE, WEATHER, INPUT, CORE = DEPLOY.PACKAGES


def shell_body(wrapped):
    return shlex.split(wrapped.rsplit('; ' + DEPLOY.BB + ' printf ', 1)[0])[2]


class DeviceFixture:
    """Small command-aware filesystem/pm fixture, not an executable adb shim."""
    def __init__(self, folder, packages):
        self.folder = folder
        self.selected = packages
        self.files = {}
        self.installed = {}
        self.candidates = {}
        self.calls = []
        self.fail_label = None
        self.fail_kind = 'runtime'
        self.fail_cleanup = False
        self.df_output = None
        self.free_kib = 1024 * 1024
        self.low_after_stage = False
        self.low_after_state = False
        self.low_stage_mount = False
        self.shared_fs = True
        self.command_installs = []
        self.cert_mismatch = False
        for pkg in packages:
            remote = '/data/app/' + pkg + '-old.apk'
            self.installed[pkg] = remote
            self.files[remote] = ('old-' + pkg).encode()

    def candidate(self, pkg):
        file = self.folder / (pkg + '.apk')
        with zipfile.ZipFile(file, 'w') as archive:
            archive.writestr('classes.dex', 'test code for ' + pkg)
        self.candidates[str(file)] = pkg
        return file

    def output(self, text='', rc=0, stderr=''):
        return subprocess.CompletedProcess([], rc, text, stderr)

    def run(self, argv, **kwargs):
        assert kwargs['capture_output'] and kwargs['text']
        assert kwargs['timeout'] > 0
        label = self.current_report()['steps'][-1]['label']
        self.calls.append((label, argv))
        if label == self.fail_label:
            if self.fail_kind == 'timeout':
                raise subprocess.TimeoutExpired(argv, kwargs['timeout'])
            if self.fail_kind == 'interrupt':
                raise KeyboardInterrupt('injected interrupt')
            if self.fail_kind == 'spawn':
                raise OSError('injected spawn failure')
            if self.fail_kind == 'shell':
                return self.output('failure\n__XB_RC_1\n')
            if self.fail_kind == 'missing-marker':
                return self.output('Success\n')
            if self.fail_kind == 'spoof-marker':
                return self.output('__XB_RC_0\nerror\n__XB_RC_1\n')
            if self.fail_kind == 'hash':
                return self.output('0' * 64 + '  ignored\n__XB_RC_0\n')
            if self.fail_kind == 'pm':
                return self.output('Failure [INSTALL_FAILED_INTERNAL_ERROR]\n__XB_RC_0\n')
            if self.fail_kind == 'empty-path':
                return self.output('\n__XB_RC_0\n')
            if self.fail_kind == 'changed-then-timeout':
                self.install_from_shell(argv[-1])
                raise subprocess.TimeoutExpired(argv, kwargs['timeout'])
            return self.output('injected failure', 1)
        executable = Path(argv[0]).name
        if executable == 'aapt':
            return self.output("package: name='" + self.candidates[argv[-1]] + "' versionCode='1'\n")
        if executable == 'apksigner':
            cert = 'b' * 64 if self.cert_mismatch and '/backup-' in argv[-1] else CERT
            return self.output('Verified using v1 scheme (JAR signing): true\n'
                               'Signer #1 certificate SHA-256 digest: ' + cert + '\n')
        assert executable == 'adb', argv
        assert argv[1:3] == ['-s', DEPLOY.SERIAL]
        action = argv[3]
        if action == 'pull':
            remote, local = argv[-2:]
            Path(local).write_bytes(self.files[remote])
            return self.output()
        if action == 'push':
            local, remote = argv[-2:]
            self.files[remote] = Path(local).read_bytes()
            return self.output()
        assert action == 'shell', argv
        cmd = shell_body(argv[4])
        result = ''
        if cmd.startswith('pm path '):
            pkg = cmd.split()[-1]
            if pkg in self.installed:
                result = 'package:' + self.installed[pkg] + '\n'
        elif cmd.startswith('p='):
            if self.df_output is not None:
                return self.output(self.df_output + '\n__XB_RC_0\n')
            free = self.free_kib
            if self.low_after_stage and any('/xb-stage-' in path for path in self.files):
                free = 1
            if self.low_after_state and any(path.endswith('.tgz') for path in self.files):
                free = 1
            path = shlex.split(cmd[2:cmd.index(';')])[0]
            if self.low_stage_mount and '/xb-stage-' in path:
                free = 1
            fs = '/dev/data' if self.shared_fs or path == '/data' or '/xb-stage-' in path else '/dev/backup'
            mount = '/data' if fs == '/dev/data' else '/data/local/xiaobai-releases'
            result = f'Filesystem 1024-blocks Used Available Capacity Mounted on\n{fs} 2097152 10 {free} 1% {mount}\n'
        elif ' stat -c %s ' in cmd:
            result = str(len(self.files[shlex.split(cmd)[-1]])) + '\n'
        elif ' du -sk ' in cmd:
            result = '4\t' + shlex.split(cmd)[-1] + '\n'
        elif ' mkdir ' in cmd or ' chmod 755 ' in cmd or cmd.startswith('am force-stop '):
            pass
        elif ' cp ' in cmd:
            words = shlex.split(cmd)
            self.files[words[3]] = self.files[words[2]]
            result = self.hash_output(words[-1])
        elif ' sha256sum ' in cmd:
            result = self.hash_output(shlex.split(cmd)[-1])
        elif ' tar -czf ' in cmd:
            target = shlex.split(cmd)[3]
            self.files[target] = b'private-state-fixture'
        elif cmd.startswith('pm install -r '):
            self.install_from_shell(argv[-1])
            result = 'Success\n'
        elif ' rm -f ' in cmd:
            if self.fail_cleanup:
                return self.output('injected cleanup failure\n__XB_RC_1\n')
            self.files.pop(shlex.split(cmd)[-1], None)
        elif ' rmdir ' in cmd:
            if self.fail_cleanup:
                return self.output('injected cleanup failure\n__XB_RC_1\n')
        else:
            raise AssertionError('Unexpected external command: ' + cmd)
        return self.output(result + '\n__XB_RC_0\n')

    def hash_output(self, path):
        import hashlib
        return hashlib.sha256(self.files[path]).hexdigest() + '  ' + path + '\n'

    def install_from_shell(self, wrapped):
        cmd = shell_body(wrapped)
        stage = shlex.split(cmd)[-1]
        pkg = Path(stage).name[:-4]
        path = '/data/app/' + pkg + '-new.apk'
        self.files[path] = self.files[stage]
        self.installed[pkg] = path
        self.command_installs.append(pkg)

    def current_report(self):
        journals = list((self.folder / "release with ' quote").glob('backup-*/journal.json'))
        assert len(journals) == 1, journals
        return json.loads(journals[0].read_text())


class DeploymentTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(prefix='xb-deployment-host-')
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)
        self.fixture = DeviceFixture(self.folder, (PLAYER, HARDWARE, CORE))
        self.apks = [self.fixture.candidate(pkg) for pkg in (CORE, HARDWARE, PLAYER)]
        self.host_free = 1024 * DEPLOY.MIB

    def run_deploy(self, fail=False, apks=None, selected=None):
        argv = ['--release', str(self.folder / "release with ' quote")]
        if apks is None:
            apks = self.apks
        if apks:
            argv += ['--install', *map(str, apks)]
        if selected:
            argv += ['--packages', *selected]
        usage = type('Usage', (), {'free': self.host_free})()
        with patch.object(DEPLOY.subprocess, 'run', side_effect=self.fixture.run), \
             patch.object(DEPLOY.shutil, 'disk_usage', return_value=usage), \
             contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
            if fail:
                with self.assertRaises((RuntimeError, OSError, subprocess.TimeoutExpired, KeyboardInterrupt)) as raised:
                    DEPLOY.main(argv)
                self.failure = raised.exception
            else:
                DEPLOY.main(argv)
        self.report = self.fixture.current_report()
        self.labels = [label for label, _ in self.fixture.calls]
        self.assertEqual(self.report['status'] == 'complete', not fail)
        for path in (self.folder / "release with ' quote").rglob('*'):
            if path.is_file():
                self.assertEqual(stat.S_IMODE(path.stat().st_mode), 0o600, str(path))
        # No incidental restarts, uninstall, broadcast or unrelated cleanup.
        for _, argv in self.fixture.calls:
            if argv[0] == 'adb' and argv[3] == 'shell':
                cmd = shell_body(argv[-1])
                self.assertNotIn('pm uninstall', cmd)
                self.assertNotIn('am start', cmd)
                self.assertNotIn('broadcast', cmd)
                self.assertNotIn('rm -rf', cmd)
        return self.report

    def assert_no_mutations(self):
        forbidden = ('backup-dir', 'pull-', 'stage-', 'quiesce-', 'state-', 'install-', 'cleanup-')
        self.assertFalse([label for label in self.labels if label.startswith(forbidden)
                          and not label.startswith('state-size-')])

    def test_success_orders_stages_backups_and_install_readback(self):
        data = self.run_deploy()
        self.assertEqual([row['package'] for row in data['installed']], [PLAYER, HARDWARE, CORE])
        self.assertEqual(self.fixture.command_installs, [PLAYER, HARDWARE, CORE])
        self.assertTrue(all(row['state_verified'] for row in data['backup']))
        self.assertTrue(all(row['removed'] for row in data['cleanup']))
        self.assertEqual(data['state_consistency'], 'quiesced')
        self.assertFalse(data['recovery']['required'])
        self.assertTrue(data['activation_required'])
        self.assertLess(self.labels.index('stage-hash-' + CORE), self.labels.index('quiesce-' + CORE))
        self.assertLess(self.labels.index('state-hash-' + CORE), self.labels.index('install-' + PLAYER))
        self.assertEqual(len(data['storage_checks']), 3)
        self.assertTrue(all('/xb-stage-' not in path for path in self.fixture.files))
        self.assertTrue(data['stage_directory_removed'])
        self.assertTrue(all(row['remote'] in self.fixture.files for row in data['backup']))

    def test_low_device_space_stops_before_writes(self):
        self.fixture.free_kib = 1
        data = self.run_deploy(fail=True)
        self.assertEqual(data['failure']['phase'], 'preflight')
        self.assertFalse(data['activation_required'])
        self.assert_no_mutations()

    def test_low_host_space_stops_before_writes(self):
        self.host_free = 1
        self.run_deploy(fail=True)
        self.assert_no_mutations()

    def test_malformed_df_stops_before_writes(self):
        self.fixture.df_output = 'Filesystem Size Used Available Use% Mounted on\n/data 2G 1G 1G 50% /data'
        self.run_deploy(fail=True)
        self.assert_no_mutations()

    def test_shared_mount_budget_combines_all_peak_bytes(self):
        data = self.run_deploy()
        check = data['storage_checks'][0]
        plan = data['storage_plan']
        self.assertEqual(len(check['device']), 1)
        self.assertEqual(check['device'][0]['required'], sum(plan.values()))
        self.assertEqual(check['host']['required'], plan['apk_backup'] + plan['state_backup'] + DEPLOY.RESERVE)

    def test_separate_mount_budgets_do_not_borrow_free_bytes(self):
        self.fixture.shared_fs = False
        data = self.run_deploy()
        rows = data['storage_checks'][0]['device']
        self.assertEqual(len(rows), 2)
        self.assertEqual(rows[1]['required'], data['storage_plan']['install']
                         + data['storage_plan']['stage'] + DEPLOY.RESERVE)

    def test_free_space_rechecked_before_quiescing(self):
        self.fixture.low_after_stage = True
        data = self.run_deploy(fail=True)
        self.assertEqual(data['storage_checks'][-1]['phase'], 'before-quiesce')
        self.assertEqual(data['quiesce_attempted'], [])
        self.assertTrue(all(row['removed'] for row in data['cleanup']))

    def test_free_space_rechecked_after_state_backup(self):
        self.fixture.low_after_state = True
        data = self.run_deploy(fail=True)
        self.assertEqual(data['storage_checks'][-1]['phase'], 'before-install')
        self.assertEqual(data['install_attempts'], [])
        self.assertTrue(data['recovery']['required'])
        self.assertTrue(all(row['state_verified'] for row in data['backup']))

    def test_duplicate_package_fails_before_device_commands(self):
        self.run_deploy(fail=True, apks=[self.apks[0], self.apks[0]])
        self.assertFalse(any(argv[0] == 'adb' for _, argv in self.fixture.calls))

    def test_candidate_outside_selection_fails_before_device_commands(self):
        self.run_deploy(fail=True, selected=[PLAYER])
        self.assertFalse(any(argv[0] == 'adb' for _, argv in self.fixture.calls))

    def test_targeted_subset_does_not_stop_other_packages(self):
        data = self.run_deploy(apks=[self.apks[-1]], selected=[PLAYER])
        self.assertEqual(data['quiesced'], [PLAYER])
        self.assertEqual([row['package'] for row in data['backup']], [PLAYER])

    def test_stage_mount_is_checked_independently(self):
        self.fixture.low_stage_mount = True
        self.run_deploy(fail=True)
        self.assert_no_mutations()

    def test_stage_permissions_and_private_backup_paths_are_distinct(self):
        data = self.run_deploy()
        commands = {label: shell_body(argv[-1]) for label, argv in self.fixture.calls
                    if argv[0] == 'adb' and argv[3] == 'shell'}
        self.assertIn('chmod 755', commands['stage-dir-mode'])
        self.assertIn('chmod 644', commands['stage-hash-' + PLAYER])
        self.assertIn('chmod 700', commands['backup-dir'])
        self.assertIn('chmod 600', commands['remote-backup-' + PLAYER])
        self.assertTrue(data['stage_directory'].startswith('/data/local/tmp/xb-stage-'))
        self.assertFalse(data['stage_directory'].startswith(data['remote_backup']))

    def test_stage_directory_failure_is_journaled_without_quiesce(self):
        self.fixture.fail_label = 'stage-dir'
        data = self.run_deploy(fail=True)
        self.assertEqual(data['failure']['phase'], 'staging')
        self.assertEqual(data['quiesce_attempted'], [])
        self.assertNotIn('cleanup-stage-dir', self.labels)
        self.assertEqual(data['recovery']['stage_directory_remaining'], data['stage_directory'])

    def test_backup_pull_failure_prevents_staging(self):
        self.fixture.fail_label = 'pull-' + HARDWARE
        data = self.run_deploy(fail=True)
        self.assertEqual(data['staged'], [])
        self.assertEqual(data['quiesce_attempted'], [])
        self.assertEqual(len(data['backup']), 1)

    def test_state_pull_failure_preserves_verified_apk_snapshots(self):
        self.fixture.fail_label = 'pull-state-' + HARDWARE
        self.fixture.fail_kind = 'timeout'
        data = self.run_deploy(fail=True)
        self.assertEqual(data['install_attempts'], [])
        self.assertEqual(len(data['backup']), 3)
        self.assertTrue(all(row['apk_verified'] for row in data['backup']))
        self.assertFalse(data['backup'][1]['state_verified'])

    def test_journal_replace_failure_leaves_previous_json_and_original_error(self):
        original_replace = DEPLOY.os.replace
        calls = []

        def fail_once(source, destination):
            calls.append(destination)
            if len(calls) == 2:
                raise OSError('injected journal replacement failure')
            return original_replace(source, destination)

        with patch.object(DEPLOY.os, 'replace', side_effect=fail_once):
            data = self.run_deploy(fail=True)
        self.assertEqual(data['failure']['type'], 'OSError')
        self.assertIn('journal replacement failure', str(self.failure))
        self.assertEqual(data['install_attempts'], [])

    def test_backup_only_has_no_quiesce_stage_or_install(self):
        data = self.run_deploy(apks=[])
        self.assertEqual(data['state_consistency'], 'live-provisional')
        self.assertFalse(data['activation_required'])
        self.assertEqual(data['staged'], [])
        self.assertEqual(data['quiesced'], [])
        self.assertEqual(data['install_attempts'], [])
        self.assertTrue(all(row['state_verified'] for row in data['backup']))

    def test_remote_backup_hash_must_match(self):
        self.fixture.fail_label = 'remote-backup-' + PLAYER
        self.fixture.fail_kind = 'hash'
        data = self.run_deploy(fail=True)
        self.assertEqual(data['backup'], [])
        self.assertEqual(data['quiesced'], [])

    def test_signer_mismatch_prevents_stopping_apps(self):
        self.fixture.cert_mismatch = True
        data = self.run_deploy(fail=True)
        self.assertEqual(data['quiesced'], [])
        self.assertEqual(data['install_attempts'], [])

    def test_failed_push_is_included_in_cleanup(self):
        self.fixture.fail_label = 'stage-' + HARDWARE
        data = self.run_deploy(fail=True)
        self.assertEqual(len(data['cleanup']), 2)
        self.assertTrue(all(row['removed'] for row in data['cleanup']))
        self.assertEqual(data['quiesced'], [])

    def test_staging_hash_failure_does_not_stop_apps(self):
        self.fixture.fail_label = 'stage-hash-' + HARDWARE
        self.fixture.fail_kind = 'hash'
        data = self.run_deploy(fail=True)
        self.assertEqual(data['quiesced'], [])
        self.assertEqual(len(data['cleanup']), 2)

    def test_partial_quiesce_is_recorded_before_shell(self):
        self.fixture.fail_label = 'quiesce-' + INPUT
        self.fixture.fail_kind = 'timeout'
        data = self.run_deploy(fail=True)
        self.assertEqual(data['quiesced'], [CORE])
        self.assertEqual(data['quiesce_attempted'], [CORE, INPUT])
        self.assertEqual(data['recovery']['possibly_stopped'], [CORE, INPUT])
        self.assertTrue(data['activation_required'])
        self.assertEqual(data['install_attempts'], [])
        self.assertEqual(data['state_consistency'], 'partially-quiesced')

    def test_state_archive_failure_prevents_all_installs(self):
        self.fixture.fail_label = 'state-' + HARDWARE
        self.fixture.fail_kind = 'shell'
        data = self.run_deploy(fail=True)
        self.assertEqual(data['install_attempts'], [])
        self.assertTrue(data['backup'][0]['state_verified'])
        self.assertFalse(data['backup'][1]['state_verified'])
        self.assertTrue(data['recovery']['required'])

    def test_state_hash_mismatch_prevents_all_installs(self):
        self.fixture.fail_label = 'state-hash-' + CORE
        self.fixture.fail_kind = 'hash'
        data = self.run_deploy(fail=True)
        self.assertEqual(data['install_attempts'], [])
        self.assertFalse(data['backup'][-1]['state_verified'])

    def test_second_install_failure_keeps_verified_first_and_uncertain_second(self):
        self.fixture.fail_label = 'install-' + HARDWARE
        self.fixture.fail_kind = 'pm'
        data = self.run_deploy(fail=True)
        self.assertEqual([row['package'] for row in data['installed']], [PLAYER])
        self.assertEqual([row['status'] for row in data['install_attempts']], ['verified', 'attempted'])
        self.assertEqual(len(data['recovery']['packages']), 2)
        self.assertNotIn('install-' + CORE, self.labels)
        self.assertTrue(all(row['backup']['state_verified'] for row in data['recovery']['packages']))

    def test_timeout_after_pm_mutation_is_recoverable_from_journal(self):
        self.fixture.fail_label = 'install-' + HARDWARE
        self.fixture.fail_kind = 'changed-then-timeout'
        data = self.run_deploy(fail=True)
        self.assertEqual(self.fixture.command_installs, [PLAYER, HARDWARE])
        self.assertEqual(data['install_attempts'][1]['status'], 'attempted')
        self.assertEqual(data['failure']['type'], 'TimeoutExpired')
        self.assertTrue(data['recovery']['required'])
        self.assertTrue(all(row['removed'] for row in data['cleanup']))

    def test_successful_pm_with_failed_hash_is_not_reported_verified(self):
        self.fixture.fail_label = 'installed-hash-' + HARDWARE
        self.fixture.fail_kind = 'hash'
        data = self.run_deploy(fail=True)
        self.assertEqual(data['install_attempts'][1]['status'], 'command-succeeded')
        self.assertEqual(len(data['installed']), 1)
        self.assertEqual(len(data['recovery']['packages']), 2)

    def test_missing_installed_path_stays_unverified(self):
        self.fixture.fail_label = 'installed-path-' + PLAYER
        self.fixture.fail_kind = 'empty-path'
        data = self.run_deploy(fail=True)
        self.assertEqual(data['installed'], [])
        self.assertEqual(data['install_attempts'][0]['status'], 'command-succeeded')

    def test_missing_shell_marker_fails_even_with_success_output(self):
        self.fixture.fail_label = 'install-' + PLAYER
        self.fixture.fail_kind = 'missing-marker'
        data = self.run_deploy(fail=True)
        self.assertEqual(data['installed'], [])

    def test_earlier_success_marker_does_not_hide_final_shell_failure(self):
        self.fixture.fail_label = 'install-' + PLAYER
        self.fixture.fail_kind = 'spoof-marker'
        data = self.run_deploy(fail=True)
        self.assertEqual(data['installed'], [])

    def test_keyboard_interrupt_preserves_attempt_and_runs_cleanup(self):
        self.fixture.fail_label = 'install-' + PLAYER
        self.fixture.fail_kind = 'interrupt'
        data = self.run_deploy(fail=True)
        self.assertEqual(data['failure']['type'], 'KeyboardInterrupt')
        self.assertEqual(len(data['install_attempts']), 1)
        self.assertTrue(all(row['removed'] for row in data['cleanup']))

    def test_cleanup_failure_does_not_mask_original_exception(self):
        self.fixture.fail_label = 'install-' + HARDWARE
        self.fixture.fail_kind = 'timeout'
        self.fixture.fail_cleanup = True
        data = self.run_deploy(fail=True)
        self.assertIsInstance(self.failure, subprocess.TimeoutExpired)
        self.assertEqual(data['failure']['phase'], 'installing')
        self.assertEqual(len(data['cleanup']), 3)
        self.assertEqual(len(data['recovery']['staging_remaining']), 3)

    def test_cleanup_failure_after_success_is_not_full_success(self):
        self.fixture.fail_cleanup = True
        data = self.run_deploy(fail=True)
        self.assertEqual(data['status'], 'cleanup-failed')
        self.assertEqual(len(data['installed']), 3)
        self.assertEqual(len(data['cleanup']), 3)

    def test_new_package_failure_has_no_invented_rollback(self):
        self.fixture.installed.pop(HARDWARE)
        self.fixture.fail_label = 'installed-hash-' + HARDWARE
        self.fixture.fail_kind = 'hash'
        data = self.run_deploy(fail=True)
        row = data['recovery']['packages'][1]
        self.assertIsNone(row['backup'])
        self.assertEqual(row['action'], 'review-new-install-no-prior-backup')

    def test_spawn_error_is_journaled(self):
        self.fixture.fail_label = 'stage-' + PLAYER
        self.fixture.fail_kind = 'spawn'
        data = self.run_deploy(fail=True)
        step = next(row for row in data['steps'] if row['label'] == self.fixture.fail_label)
        self.assertEqual(step['status'], 'error')
        self.assertEqual(step['error'], 'OSError')
        self.assertEqual(len(data['cleanup']), 1)

    def test_disk_error_recording_timeout_preserves_transport_failure(self):
        self.fixture.fail_label = 'install-' + HARDWARE
        self.fixture.fail_kind = 'timeout'
        original_replace = DEPLOY.os.replace

        def fail_error_write(source, destination):
            pending = json.loads(Path(source).read_text())
            step = pending['steps'][-1] if pending['steps'] else {}
            if step.get('error') == 'TimeoutExpired':
                raise OSError('injected journal disk error')
            return original_replace(source, destination)

        with patch.object(DEPLOY.os, 'replace', side_effect=fail_error_write):
            data = self.run_deploy(fail=True)
        self.assertIsInstance(self.failure, subprocess.TimeoutExpired)
        self.assertEqual(data['failure']['type'], 'TimeoutExpired')
        self.assertTrue(all(row['removed'] for row in data['cleanup']))


class ParserTests(unittest.TestCase):
    def test_posix_df_and_crlf(self):
        text = 'Filesystem 1024-blocks Used Available Capacity Mounted on\r\n/dev/data 1000 10 990 1% /data\r\n'
        self.assertEqual(DEPLOY.parse_df(text)['free'], 990 * 1024)

    def test_invalid_df_is_not_treated_as_unlimited_space(self):
        for body in ('', 'df: error', 'Filesystem 1K-blocks Used Available Use% Mounted on\n/dev/a 1 0 1 0% /data',
                     'Filesystem 1024-blocks Used Available Capacity Mounted on\n/dev/a 1 0 -1 0% /data',
                     'Filesystem 1024-blocks Used Available Capacity Mounted on\n/dev/a 1 0 2 0% /data'):
            with self.subTest(body=body), self.assertRaises(RuntimeError):
                DEPLOY.parse_df(body)

    def test_size_requires_one_numeric_row(self):
        for body in ('error', '-1 /data', '1 /data\n2 /other', ''):
            with self.subTest(body=body), self.assertRaises(RuntimeError):
                DEPLOY.parse_size(body)
        self.assertEqual(DEPLOY.parse_size('12\t/data\n'), 12)

    def test_package_path_accepts_absence_but_not_error_or_splits(self):
        self.assertIsNone(DEPLOY.package_path(''))
        self.assertEqual(DEPLOY.package_path('package:/data/app/test.apk\r\n'), '/data/app/test.apk')
        for body in ('Error: package manager offline', 'package:/a.apk\npackage:/b.apk'):
            with self.subTest(body=body), self.assertRaises(RuntimeError):
                DEPLOY.package_path(body)

    def test_hash_is_exact_field_not_substring(self):
        sha = 'a' * 64
        DEPLOY.check_hash(sha + '  /data/file', sha)
        for body in ('error ' + sha, '0' + sha + ' /data/file', sha + ' /a\n' + sha + ' /b'):
            with self.subTest(body=body), self.assertRaises(RuntimeError):
                DEPLOY.check_hash(body, sha)


if __name__ == '__main__':
    unittest.main()
