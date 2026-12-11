package i2f.ai.std.agent.hitl.test;

import i2f.ai.std.tool.annotations.ToolParam;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * @author Ice2Faith
 * @date 2026/12/11 15:29
 * @desc
 */
@Data
@NoArgsConstructor
public class DateVo {
    @ToolParam(description = "year value, such 2006 or 1994")
    protected int year;
    @ToolParam(description = "month value, month of year, should in range [1,12]")
    protected int month;
    @ToolParam(description = "day value, day of month, should in range [1,31]")
    protected int day;
    @ToolParam(description = "hour value, hour of day, should in range [0,23]")
    protected int hour;
    @ToolParam(description = "minute value, minute of hour, should in range [0,59]")
    protected int min;
    @ToolParam(description = "second value, second of minute, should in range [0,59]")
    protected int sec;
}
