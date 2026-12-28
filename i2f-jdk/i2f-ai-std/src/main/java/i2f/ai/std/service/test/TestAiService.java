package i2f.ai.std.service.test;

import i2f.ai.std.agent.hitl.HitlAgent;
import i2f.ai.std.agent.hitl.service.HitlServiceDynamicProxyHandler;
import i2f.ai.std.agent.hitl.service.HitlServices;
import i2f.context.impl.ListableNamingContext;
import i2f.context.std.INamingContext;


/**
 * @author Ice2Faith
 * @date 2026/3/30 10:48
 * @desc
 */
public class TestAiService {
    public static void main(String[] args) {
        ListableNamingContext ctx = new ListableNamingContext();
        ctx.addBean("aiAgent", new HitlAgent());
        INamingContext context = ctx;

        HitlServiceDynamicProxyHandler handler = new HitlServiceDynamicProxyHandler(context);
        SampleAiService service = HitlServices.create(SampleAiService.class, handler);

        String ret = service.orderProcess("撤销该订单", "1001");
        System.out.println(ret);
    }
}
