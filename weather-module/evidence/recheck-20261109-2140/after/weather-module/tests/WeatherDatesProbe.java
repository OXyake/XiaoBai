import com.xiaobai.module.*;
import org.json.*;

/** Read-only observations for the module-api owner; not an assertion of acceptance. */
public final class WeatherDatesProbe {
    public static void main(String[] args) throws Exception {
        String[] texts = {"下周天气", "未来一周天气", "未来17天天气", "未来100天天气", "未来二十一天天气", "明天到后天天气", "下个月天气", "下周日天气", "下周末天气"};
        String[] desired = {"offset=7,days=7", "offset=0,days=7", "range_error", "range_error", "range_error", "offset=1,days=2", "unsupported_date", "offset=13,days=1", "offset=12,days=2"};
        for (int i = 0; i < texts.length; i++) {
            JSONObject row = new JSONObject().put("text", texts[i]).put("timezone", "Asia/Shanghai")
                    .put("now_ms", 1794182400000L).put("expected_contract", desired[i]);
            try {
                WeatherDates.Range range = WeatherDates.parse(texts[i], "Asia/Shanghai", 1794182400000L);
                row.put("observed", "offset=" + range.offset + ",days=" + range.days);
                row.put("date", range.date == null ? JSONObject.NULL : range.date);
            } catch (IllegalArgumentException e) { row.put("observed", "error:" + e.getMessage()); }
            System.out.println(row.toString());
        }
    }
}
