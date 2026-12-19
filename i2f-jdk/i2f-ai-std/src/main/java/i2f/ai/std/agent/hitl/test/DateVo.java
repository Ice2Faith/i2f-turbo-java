package i2f.ai.std.agent.hitl.test;

import i2f.ai.std.tool.annotations.ToolParam;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 结构化输出示例结果对象：日期时间
 *
 * @author Ice2Faith
 * @date 2026/12/11 15:29
 * @desc 日期时间结果示例
 */
@Data
@NoArgsConstructor
public class DateVo {
    /**
     * 年
     */
    @ToolParam(description = "year value, such 2006 or 1994")
    protected int year;
    /**
     * 月（1-12）
     */
    @ToolParam(description = "month value, month of year, should in range [1,12]")
    protected int month;
    /**
     * 日（1-31）
     */
    @ToolParam(description = "day value, day of month, should in range [1,31]")
    protected int day;
    /**
     * 时（0-23）
     */
    @ToolParam(description = "hour value, hour of day, should in range [0,23]")
    protected int hour;
    /**
     * 分（0-59）
     */
    @ToolParam(description = "minute value, minute of hour, should in range [0,59]")
    protected int min;
    /**
     * 秒（0-59）
     */
    @ToolParam(description = "second value, second of minute, should in range [0,59]")
    protected int sec;
}
