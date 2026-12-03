"""Deterministic date-contract regressions; javac/java only, no device/network.

Each row is an independently counted test against the production WeatherDates.
The first nine rows preserve the original WeatherDatesProbe contract.
"""
from datetime import datetime, timezone
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
MONDAY = 1794182400000
SHANGHAI = 'Asia/Shanghai'


def instant(iso):
    return int(datetime.fromisoformat(iso).replace(tzinfo=timezone.utc).timestamp() * 1000)


def result(offset, days=1, date=None):
    return f'range|{offset}|{days}|{date or "null"}'


# name, input, expected output, optional timezone / clock
CASES = [
    ('reported_next_week', '下周天气', result(7, 7)),
    ('reported_rolling_week', '未来一周天气', result(0, 7)),
    ('reported_seventeen_days', '未来17天天气', 'error|date_out_of_range'),
    ('reported_hundred_days', '未来100天天气', 'error|date_out_of_range'),
    ('reported_chinese_twenty_one', '未来二十一天天气', 'error|date_out_of_range'),
    ('reported_relative_interval', '明天到后天天气', result(1, 2)),
    ('reported_next_month', '下个月天气', 'error|unsupported_date'),
    ('reported_next_sunday', '下周日天气', result(13)),
    ('reported_next_weekend', '下周末天气', result(12, 2)),
    ('default_today', '上海天气怎么样', result(0)),
    ('relative_today', '今天天气', result(0)),
    ('relative_tomorrow', '明天天气', result(1)),
    ('relative_after_tomorrow', '后天天气', result(2)),
    ('relative_three_days', '大后天天气', result(3)),
    ('relative_start_count', '明天起未来三天', result(1, 3)),
    ('week_start_count', '下周一起两天', result(7, 2)),
    ('chinese_two', '接下来两天天气', result(0, 2)),
    ('arabic_seven', '未来7天天气', result(0, 7)),
    ('rolling_week_bare', '一周天气', result(0, 7)),
    ('rolling_week_alias', '未来一个星期天气', result(0, 7)),
    ('next_week_alias', '下星期天气', result(7, 7)),
    ('weekday_tian', '周天', result(6)),
    ('weekday_tian_weather', '周天天气', result(6)),
    ('weekday_sunday_alias', '星期天天气', result(6)),
    ('next_week_not_sunday', '下周 天气', result(7, 7)),
    ('friday', '周五天气', result(4)),
    ('weekend', '周末天气', result(5, 2)),
    ('relative_interval_inclusive', '从今天到大后天天气', result(0, 4)),
    ('relative_interval_same', '明天至明天天气', result(1)),
    ('weekday_interval', '周五到周日天气', result(4, 3)),
    ('iso_interval', '2026-11-10至2026-11-12天气', result(1, 3, '2026-11-10')),
    ('relative_iso_interval', '明天到2026-11-12天气', result(1, 3, '2026-11-10')),
    ('iso_relative_interval', '2026-11-10到后天天气', result(1, 2, '2026-11-10')),
    ('interval_reverse', '后天到明天天气', 'error|date_out_of_range'),
    ('interval_over_max', '今天到下周一天气', 'error|date_out_of_range'),
    ('multiple_relative_dates', '明天后天天气', 'error|ambiguous_date'),
    ('disjoint_relative_dates', '明天和后天天气', 'error|ambiguous_date'),
    ('multiple_iso_dates', '2026-11-10和2026-11-12天气', 'error|ambiguous_date'),
    ('relative_and_weekday', '明天周五天气', 'error|ambiguous_date'),
    ('relative_and_iso_conflict', '明天2026-11-12天气', 'error|ambiguous_date'),
    ('multiple_counts', '未来三天和五天天气', 'error|ambiguous_date'),
    ('interval_extra_count', '明天到后天三天天气', 'error|ambiguous_date'),
    ('interval_three_endpoints', '今天到明天到后天天气', 'error|ambiguous_date'),
    ('incomplete_interval', '明天到天气', 'error|unsupported_date'),
    ('unknown_endpoint', '明天到下个月天气', 'error|unsupported_date'),
    ('zero_days', '未来0天天气', 'error|date_out_of_range'),
    ('eight_days', '未来八天天气', 'error|date_out_of_range'),
    ('ten_days', '未来十天天气', 'error|date_out_of_range'),
    ('eleven_days', '未来十一天天气', 'error|date_out_of_range'),
    ('twenty_days', '未来二十天天气', 'error|date_out_of_range'),
    ('hundred_and_one', '未来一百零一天天气', 'error|date_out_of_range'),
    ('long_arabic_count', '未来' + '9' * 80 + '天天气', 'error|date_out_of_range'),
    ('arabic_suffix_not_truncated', '未来101天天气', 'error|date_out_of_range'),
    ('two_weeks', '未来两周天气', 'error|date_out_of_range'),
    ('negative_count', '未来-1天天气', 'error|unsupported_date'),
    ('fractional_count', '未来1.5天天气', 'error|unsupported_date'),
    ('next_year', '明年天气', 'error|unsupported_date'),
    ('month_day', '11月10号天气', 'error|unsupported_date'),
    ('month_with_known_date', '明天下个月天气', 'error|unsupported_date'),
    ('next_next_week', '下下周天气', 'error|unsupported_date'),
    ('unknown_day_count', '未来几天天气', 'error|unsupported_date'),
    ('yesterday', '昨天天气', 'error|past_date'),
    ('day_before_yesterday', '前天天气', 'error|past_date'),
    ('last_week', '上周五天气', 'error|past_date'),
    ('iso_date', '2026-11-10天气', result(1, 1, '2026-11-10')),
    ('iso_with_count', '2026-11-10起三天天气', result(1, 3, '2026-11-10')),
    ('iso_invalid', '2026-02-30天气', 'error|invalid_date'),
    ('iso_bad_width', '2026-11-9天气', 'error|unsupported_date'),
    ('iso_embedded_digits', '12026-11-10天气', 'error|unsupported_date'),
    ('iso_past', '2026-11-08天气', 'error|date_out_of_range'),
    ('horizon_last_day', '2026-11-24天气', result(15, 1, '2026-11-24')),
    ('horizon_overflow', '2026-11-24起两天天气', 'error|date_out_of_range'),
    ('horizon_beyond', '2026-11-25天气', 'error|date_out_of_range'),
    ('saturday_weekend', '周末天气', result(0, 2), SHANGHAI, MONDAY + 5 * 86400000),
    ('sunday_weekend', '周末天气', result(0), SHANGHAI, MONDAY + 6 * 86400000),
    ('sunday_next_weekend', '下周末天气', result(6, 2), SHANGHAI, MONDAY + 6 * 86400000),
    ('sunday_next_week', '下周天气', result(1, 7), SHANGHAI, MONDAY + 6 * 86400000),
    ('wednesday_next_week', '下周天气', result(5, 7), SHANGHAI, MONDAY + 2 * 86400000),
    ('destination_timezone', '下周天气', result(1, 7), 'America/Los_Angeles', MONDAY),
    ('leap_interval', '2024-02-29到2024-03-01天气', result(1, 2, '2024-02-29'), SHANGHAI, instant('2024-02-28T00:00:00')),
    ('year_interval', '2026-12-31到2027-01-02天气', result(0, 3, '2026-12-31'), SHANGHAI, instant('2026-12-31T00:00:00')),
    ('dst_spring', '2026-03-08到2026-03-10天气', result(1, 3, '2026-03-08'), 'America/New_York', instant('2026-03-07T17:00:00')),
    ('dst_fall', '2026-11-01到2026-11-03天气', result(1, 3, '2026-11-01'), 'America/New_York', instant('2026-10-31T16:00:00')),
    ('local_midnight_before', '2026-11-10天气', result(1, 1, '2026-11-10'), SHANGHAI, instant('2026-11-09T15:59:59')),
    ('local_midnight_after', '2026-11-10天气', result(0, 1, '2026-11-10'), SHANGHAI, instant('2026-11-09T16:00:00')),
    ('invalid_timezone', '天气', 'error|invalid_timezone', 'Bogus/Zone'),
    ('empty_text', '', 'error|invalid_text'),
    ('blank_text', ' \t\n', 'error|invalid_text'),
    ('long_text', '天' * 513, 'error|invalid_text'),
]


class WeatherDatesTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.scratch = tempfile.TemporaryDirectory(prefix='weather-dates-')
        cls.addClassCleanup(cls.scratch.cleanup)
        cls.folder = Path(cls.scratch.name)
        sources = [ROOT / ('module-api/src/com/xiaobai/module/' + name + '.java')
                   for name in ('WeatherContract', 'WeatherDates')]
        sources.append(Path(__file__).with_name('WeatherDatesHarness.java'))
        compiled = subprocess.run(['javac', '-encoding', 'UTF-8', '--release', '8',
                                   '-d', str(cls.folder), *map(str, sources)],
                                  capture_output=True, text=True, timeout=30)
        if compiled.returncode:
            raise AssertionError(compiled.stdout + compiled.stderr)

    def run_parser(self, *args):
        parsed = subprocess.run(['java', '-cp', str(self.folder), 'WeatherDatesHarness', *map(str, args)],
                                capture_output=True, text=True, timeout=10)
        self.assertEqual(parsed.returncode, 0, parsed.stdout + parsed.stderr)
        return parsed.stdout.strip()

    def case(self, name, text, expected, zone=SHANGHAI, now=MONDAY):
        self.assertEqual(self.run_parser('parse', zone, now, text), expected, name + ': ' + text)

    def test_null_text(self):
        self.assertEqual(self.run_parser('null', SHANGHAI, MONDAY, ''), 'error|invalid_text')

    def test_range_integer_overflow(self):
        self.assertEqual(self.run_parser('range', 2147483647, 2), 'error|date_out_of_range')


for case in CASES:
    setattr(WeatherDatesTests, 'test_' + case[0], lambda self, case=case: self.case(*case))


if __name__ == '__main__':
    unittest.main(verbosity=2)
