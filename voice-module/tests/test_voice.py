#!/usr/bin/env python3
"""Compile unchanged production Java; exercise real nv-websocket on loopback.
Android service/Log/Base64 are host stubs, never replacement ASR implementations.
"""
import base64
import hashlib
import hmac
import json
import os
from pathlib import Path
import socket
import struct
import subprocess
import tempfile
import threading
import time
import unittest
from urllib.parse import urlsplit, parse_qs

ROOT = Path(os.environ.get('VOICE_SOURCE_ROOT', Path(__file__).resolve().parents[2]))
HERE = Path(__file__).resolve().parent
STUBS = {
    'android/util/Log.java': '''package android.util; public class Log {public static int i(String t,String m){System.err.println(t+": "+m);return 0;}public static int w(String t,String m){System.err.println(t+": "+m);return 0;}}''',
    'android/util/Base64.java': '''package android.util; public class Base64 {public static final int NO_WRAP=2;public static String encodeToString(byte[] b,int f){return java.util.Base64.getEncoder().encodeToString(b);}}''',
    'android/content/Context.java': '''package android.content; public class Context { public static final String CONNECTIVITY_SERVICE="connectivity";public Object manager;public Object getSystemService(String s){return manager;}public java.io.File getFilesDir(){return new java.io.File(".");}}''',
    'android/content/Intent.java': 'package android.content; public class Intent {}',
    'android/app/Service.java': '''package android.app; public class Service extends android.content.Context {public void onCreate(){}public void onDestroy(){}public android.os.IBinder onBind(android.content.Intent i){return null;}}''',
    'android/os/IBinder.java': 'package android.os; public interface IBinder {}',
    'android/os/RemoteException.java': 'package android.os; public class RemoteException extends Exception {}',
    'android/net/NetworkInfo.java': '''package android.net; public class NetworkInfo {private final boolean connected;public NetworkInfo(boolean c){connected=c;}public boolean isConnected(){return connected;}}''',
    'android/net/ConnectivityManager.java': '''package android.net; public class ConnectivityManager {public NetworkInfo network;public boolean broken;public NetworkInfo getActiveNetworkInfo(){if(broken)throw new SecurityException();return network;}}''',
    'com/xiaobai/module/IVoiceModule.java': '''package com.xiaobai.module; public interface IVoiceModule {String transcribe(byte[] b,int n) throws android.os.RemoteException;String streamBegin() throws android.os.RemoteException;String streamFeed(byte[] b,int n) throws android.os.RemoteException;String streamFinish() throws android.os.RemoteException;abstract class Stub implements IVoiceModule,android.os.IBinder {}}''',
}


def compile_java(work):
    paths = []
    for name, text in STUBS.items():
        path = work / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)
        paths.append(path)
    cp = os.pathsep.join(map(str, [HERE / 'lib/android-json-0.0.20131108.vaadin1.jar', ROOT / 'voice-module/libs/nv-websocket-client.jar']))
    command = ['javac', '-encoding', 'UTF-8', '-cp', cp, '-d', str(work), *map(str, paths), *map(str, (ROOT / 'voice-module/src').rglob('*.java')), str(HERE / 'VoiceHarness.java')]
    p = subprocess.run(command, capture_output=True, text=True)
    if p.returncode:
        raise RuntimeError(p.stdout + p.stderr)
    return str(work) + os.pathsep + cp


class Peer:
    """Minimal RFC6455 server; captures exact application frames and arrival times."""
    def __init__(self, mode='success'):
        self.mode = mode
        self.frames = []
        self.errors = []
        self.lock = threading.Lock()
        self.listener = socket.socket()
        self.listener.bind(('127.0.0.1', 0))
        self.listener.listen()
        self.listener.settimeout(.1)
        self.endpoint = 'ws://127.0.0.1:%d/v2/iat' % self.listener.getsockname()[1]
        self.stopped = threading.Event()
        self.workers = []
        self.thread = threading.Thread(target=self.accept, daemon=True)
        self.thread.start()

    def accept(self):
        while not self.stopped.is_set():
            try:
                conn, _ = self.listener.accept()
            except socket.timeout:
                continue
            except OSError:
                break
            worker = threading.Thread(target=self.serve, args=(conn,), daemon=True)
            self.workers.append(worker)
            worker.start()

    @staticmethod
    def read(conn, n):
        data = b''
        while len(data) < n:
            more = conn.recv(n-len(data))
            if not more:
                raise EOFError()
            data += more
        return data

    @staticmethod
    def send(conn, obj):
        payload = json.dumps(obj, ensure_ascii=False).encode()
        length = len(payload)
        header = bytes([0x81, length]) if length < 126 else b'\x81\x7e' + struct.pack('!H', length)
        conn.sendall(header + payload)

    @staticmethod
    def result(status, text, sn=0):
        return {'code': 0, 'data': {'status': status, 'result': {'sn': sn, 'ws': [{'cw': [{'w': text}, {'w': 'NOT_BEST'}]}]}}}

    def serve(self, conn):
        try:
            conn.settimeout(3)
            header = b''
            while not header.endswith(b'\r\n\r\n'):
                header += self.read(conn, 1)
            headers = dict(line.split(':', 1) for line in header.decode().split('\r\n')[1:] if ':' in line)
            key = headers['Sec-WebSocket-Key'].strip()
            if self.mode == 'handshake_error':
                conn.sendall(b'HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n')
                return
            accept = base64.b64encode(hashlib.sha1((key + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11').encode()).digest())
            conn.sendall(b'HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ' + accept + b'\r\n\r\n')
            count = 0
            while not self.stopped.is_set():
                first, second = self.read(conn, 2)
                length = second & 127
                if length == 126:
                    length = struct.unpack('!H', self.read(conn, 2))[0]
                elif length == 127:
                    length = struct.unpack('!Q', self.read(conn, 8))[0]
                mask = self.read(conn, 4) if second & 128 else None
                payload = self.read(conn, length)
                if mask:
                    payload = bytes(c ^ mask[i % 4] for i, c in enumerate(payload))
                if first & 15 == 8:
                    break
                if first & 15 != 1:
                    continue
                frame = json.loads(payload)
                with self.lock:
                    self.frames.append({'at': time.monotonic(), 'frame': frame})
                count += 1
                if count == 1 and self.mode in ('error', 'early_close', 'partial_close', 'early_final'):
                    if self.mode == 'error':
                        self.send(conn, {'code': 10105, 'message': 'SECRET_URL_MUST_NOT_LOG'})
                    elif self.mode == 'partial_close':
                        self.send(conn, self.result(1, '不可返回'))
                    elif self.mode == 'early_final':
                        self.send(conn, self.result(2, '提前结束'))
                    return
                if frame['data']['status'] == 2:
                    if self.mode == 'timeout':
                        self.send(conn, self.result(1, '不可返回'))
                        time.sleep(.8)
                    elif self.mode == 'malformed':
                        self.send(conn, {'code': 0, 'data': 'invalid'})
                    else:
                        self.send(conn, self.result(2, '测试成功'))
        except (EOFError, OSError):
            pass
        except Exception as exc:
            self.errors.append(repr(exc))
        finally:
            conn.close()

    def close(self):
        self.stopped.set()
        self.listener.close()
        self.thread.join(1)
        for worker in self.workers:
            worker.join(3)


class VoiceTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='voice-asr-test-')
        cls.addClassCleanup(cls.temp.cleanup)
        cls.work = Path(cls.temp.name)
        cls.cp = compile_java(cls.work)
        cls.evidence = []

    @classmethod
    def tearDownClass(cls):
        path = os.environ.get('VOICE_TEST_EVIDENCE')
        if path:
            Path(path).parent.mkdir(parents=True, exist_ok=True)
            Path(path).write_text(json.dumps(cls.evidence, ensure_ascii=False, indent=2) + '\n')

    def run_java(self, *args):
        command = ['java', '-cp', self.cp, 'com.xiaobai.voice.VoiceHarness', *map(str, args)]
        with subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True) as proc:
            try:
                stdout, stderr = proc.communicate(timeout=8)
            except subprocess.TimeoutExpired:
                dump = subprocess.run(['jstack', str(proc.pid)], capture_output=True, text=True, timeout=5)
                proc.kill()
                stdout, stderr = proc.communicate()
                self.evidence.append({'test': self.id(), 'timeout': True, 'thread_dump': dump.stdout, 'stdout': stdout, 'stderr': stderr})
                self.fail('Java timeout: ' + dump.stdout)
            p = subprocess.CompletedProcess(command, proc.returncode, stdout, stderr)
        self.evidence.append({'test': self.id(), 'args': list(map(str, args)), 'returncode': p.returncode, 'stdout': p.stdout, 'stderr': p.stderr})
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertNotIn('SECRET_URL_MUST_NOT_LOG', p.stderr)
        return p.stdout.strip()

    def test_dead_stream_is_reclaimed(self):
        out = self.run_java('reclaim', self.config())
        self.assertIn('PASS|reclaim|', out)

    def config(self, obj=None):
        path = self.work / 'config.json'
        path.write_text(json.dumps(obj if obj is not None else {'xfyun': {'appid': 'test-app', 'api_key': 'test-key', 'api_secret': 'test-secret'}}))
        return path

    def network(self, mode='network', length=2560, count=None, peer_mode='success', extra=None):
        peer = Peer(peer_mode)
        try:
            args = [mode, self.config(), peer.endpoint, length]
            if mode == 'service':
                args.append(extra)
            elif mode not in ('cancel', 'close', 'busy', 'cooldown'):
                args.append(length if count is None else count)
            result = json.loads(self.run_java(*args))
        finally:
            peer.close()
            self.evidence.append({'test': self.id(), 'peer': peer_mode, 'frames': peer.frames, 'peer_errors': peer.errors})
        self.assertFalse(peer.errors)
        return result, peer.frames

    def assert_audio(self, frames, expected_length):
        objects = [x['frame'] for x in frames]
        expected_chunks = (expected_length + 1279) // 1280
        self.assertEqual([x['data']['status'] for x in objects], [0] + [1] * (expected_chunks-1) + [2])
        self.assertIn('common', objects[0])
        self.assertEqual(objects[0]['business']['dwa'], 'wpgs')
        for obj in objects[1:]:
            self.assertNotIn('common', obj)
            self.assertNotIn('business', obj)
        audio = b''.join(base64.b64decode(x['data']['audio']) for x in objects)
        self.assertEqual(audio, bytes(i % 251 for i in range(expected_length)))
        self.assertEqual(objects[-1]['data']['audio'], '')
        for a, b in zip(frames, frames[1:]):
            self.assertGreaterEqual(b['at'] - a['at'], .025, '40ms paced frames, scheduler tolerance 15ms')

    def test_01_multi_frame_real_websocket(self):
        result, frames = self.network(length=4000)
        self.assertEqual(result['result'], '测试成功')
        self.assert_audio(frames, 4000)

    def test_02_single_short_frame(self):
        for size in (2, 1000, 1280):
            with self.subTest(size=size):
                result, frames = self.network(length=size)
                self.assertEqual(result['result'], '测试成功')
                self.assert_audio(frames, size)

    def test_03_count_bounds_and_exact_frame(self):
        for length, count, expected in ((2560, 2560, 2560), (2560, 1280, 1280), (1280, 9999, 1280)):
            result, frames = self.network(length=length, count=count)
            self.assertEqual(result['result'], '测试成功')
            self.assert_audio(frames, expected)

    def test_04_invalid_input_never_connects(self):
        for mode, length, count in (('null', 1280, 1280), ('network', 0, 1000), ('network', 2, -1), ('network', 2, 0), ('network', 1280, 1001), ('network', 1920002, 1920002), ('preinterrupt', 1280, 1280)):
            with self.subTest(mode=mode, length=length, count=count):
                result, frames = self.network(mode=mode, length=length, count=count)
                self.assertEqual(result['connections'], 0)
                self.assertEqual(result['result'], '')
                self.assertEqual(frames, [])

    def test_05_errors_close_timeout_discard_partial(self):
        for mode in ('error', 'early_close', 'partial_close', 'malformed', 'timeout'):
            with self.subTest(mode=mode):
                result, frames = self.network(peer_mode=mode)
                self.assertEqual(result['result'], '')
                self.assertLess(result['elapsed_ms'], 2500)
                if mode in ('error', 'early_close', 'partial_close'):
                    self.assertEqual(len(frames), 1)

    def test_06_early_final_stops_upload(self):
        result, frames = self.network(length=32000, peer_mode='early_final')
        self.assertEqual(result['result'], '提前结束')
        self.assertEqual(len(frames), 1)

    def test_07_interrupt_close_busy(self):
        for mode in ('cancel', 'close', 'busy'):
            with self.subTest(mode=mode):
                result, frames = self.network(mode=mode, length=32000)
                self.assertEqual(result['result'], '')
                self.assertLess(len(frames), 25)
                self.assertEqual(result['connections'], 1)

    def test_08_failure_cooldown_and_expiry(self):
        for mode in ('error', 'handshake_error', 'timeout'):
            with self.subTest(mode=mode):
                result, _ = self.network(mode='cooldown', peer_mode=mode)
                self.assertEqual(result['connections'], 2)

    def test_09_service_offline_fast_skip(self):
        for state in ('null_manager', 'null_network', 'disconnected', 'exception'):
            with self.subTest(state=state):
                result, frames = self.network(mode='service', extra=state)
                self.assertEqual(result['connections'], 0)
                self.assertEqual(frames, [])

    def test_10_service_connected_and_destroy(self):
        result, frames = self.network(mode='service', extra='connected')
        self.assertEqual(result['result'], '测试成功')
        self.assert_audio(frames, 2560)

    def test_11_session_aggregation(self):
        for mode in ('merge', 'reordered'):
            self.assertIn('PASS', self.run_java('session', mode))

    def test_12_terminal_errors(self):
        for mode in ('provider', 'close', 'malformed', 'missing_status', 'bad_range', 'error', 'cancel'):
            self.assertIn('PASS', self.run_java('session', mode))

    def test_13_signing_known_vector(self):
        url = self.run_java('sign')
        params = parse_qs(urlsplit(url).query)
        date = 'Thu, 01 Jan 1970 00:00:00 GMT'
        self.assertEqual(params['date'], [date])
        origin = 'host: iat-api.xfyun.cn\ndate: ' + date + '\nGET /v2/iat HTTP/1.1'
        signature = base64.b64encode(hmac.new(b'test-secret', origin.encode(), hashlib.sha256).digest()).decode()
        self.assertEqual(base64.b64decode(params['authorization'][0]).decode(), 'api_key="test-key", algorithm="hmac-sha256", headers="host date request-line", signature="' + signature + '"')
        self.assertEqual(urlsplit(url).scheme, 'wss')

    def test_14_config_formats_reload_and_precedence(self):
        fallback = self.work / 'fallback.json'
        fallback.write_text(json.dumps({'appid': 'fallback', 'api_key': 'key', 'api_secret': 'secret'}))
        cases = [({'xfyun_appid': 'app', 'xfyun_api_key': 'key', 'xfyun_api_secret': 'secret'}, True), ({'appid': ' app ', 'api_key': 'key', 'api_secret': 'secret'}, True), ({'xfyun': {'appid': 'app', 'api_key': 'key', 'api_secret': 'secret'}}, True), ({}, False), ({'appid': None, 'api_key': 'key', 'api_secret': 'secret'}, False), ({'appid': 123, 'api_key': 'key', 'api_secret': 'secret'}, False), ({'appid': '  ', 'api_key': 'key', 'api_secret': 'secret'}, False), ({'xfyun_appid': 'app', 'api_key': 'key', 'api_secret': 'secret'}, False)]
        for obj, ready in cases:
            self.assertIn('PASS', self.run_java('config', self.config(obj), fallback, str(ready).lower(), 'reload'))
        path = self.config()
        path.write_text('{bad secret')
        self.run_java('config', path, fallback, 'false')
        path.write_text('x' * 65537)
        self.run_java('config', path, fallback, 'false')
        path.unlink()
        self.run_java('config', path, fallback, 'true')

    def test_15_tls_roots_protocols_defaults(self):
        self.assertIn('PASS', self.run_java('tls'))

    def test_16_stream_realtime_feed_returns_right_after_last_frame(self):
        """流式：边说边传。喂帧按真实时间进行，最后一帧之后应立刻拿到结果。"""
        peer = Peer('success')
        length = 19200  # 0.6 秒音频
        try:
            result = json.loads(self.run_java('stream', self.config(), peer.endpoint, length))
        finally:
            peer.close()
            self.evidence.append({'test': self.id(), 'peer': 'success', 'frames': peer.frames,
                                  'peer_errors': peer.errors})
        self.assertFalse(peer.errors)
        self.assertEqual(result['result'], '测试成功', 'streamed result')
        self.assertGreaterEqual(result['connections'], 1, 'one session for the whole utterance')
        self.assertGreaterEqual(result['audio_ms'], 500, 'realtime feed covered the audio')
        # 核心收益：结果在最后一帧后很快返回，而不是再等整段音频。
        self.assertLess(result['after_last_frame_ms'], 500, 'finish returns right after the last frame')
        # 节奏契约不变：帧仍按 ≥25ms 间隔发送（40ms 目标）。
        self.assert_audio(peer.frames, length)


if __name__ == '__main__':
    unittest.main(verbosity=2)
