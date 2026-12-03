import com.xiaobai.module.WeatherDates;

/** Host-only entry point: executes the real parser, with no Android or I/O doubles. */
public final class WeatherDatesHarness {
    public static void main(String[] args) {
        try {
            WeatherDates.Range range;
            if ("range".equals(args[0])) {
                range = new WeatherDates.Range(Integer.parseInt(args[1]), Integer.parseInt(args[2]), null);
            } else {
                String text = "null".equals(args[0]) ? null : args[3];
                range = WeatherDates.parse(text, args[1], Long.parseLong(args[2]));
            }
            System.out.println("range|" + range.offset + "|" + range.days + "|" + range.date);
        } catch (IllegalArgumentException e) {
            System.out.println("error|" + e.getMessage());
        }
    }
}
