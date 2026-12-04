package agent.forge;

import java.lang.reflect.Method;

/** Forge 反射工具：玩家名/聊天文本跨版本稳定读取。 */
public final class ForgeReflect {
    private ForgeReflect() {}

    public static Object call(Object target, String method, Object fallback) {
        try { return target.getClass().getMethod(method).invoke(target); }
        catch (Exception e) { return fallback; }
    }

    public static Object call(Object target, String method) {
        try { return target.getClass().getMethod(method).invoke(target); }
        catch (Exception e) { return null; }
    }

    public static Object firstNonNull(Object a, Object b) { return a != null ? a : b; }

    /** entity.getName().getString() 反射链。 */
    public static String entityName(Object event) {
        try {
            Object entity = event.getClass().getMethod("getEntity").invoke(event);
            Object nameComp = entity.getClass().getMethod("getName").invoke(entity);
            Object str = nameComp.getClass().getMethod("getString").invoke(nameComp);
            return String.valueOf(str);
        } catch (Exception ex) {
            return "unknown";
        }
    }
}
