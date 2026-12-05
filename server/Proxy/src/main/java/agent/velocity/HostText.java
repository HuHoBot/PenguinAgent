package agent.velocity;

import java.lang.reflect.Method;
import java.util.NoSuchElementException;

/** Resolve the host's Component type from sendMessage to avoid relocated API types. */
public final class HostText {
    private HostText() {
    }

    public static void send(Object target, String text) {
        Method send = null;
        for (Method method : target.getClass().getMethods()) {
            if (method.getName().equals("sendMessage")
                    && method.getParameterCount() == 1
                    && method.getParameterTypes()[0].getName().endsWith(".Component")) {
                send = method;
                break;
            }
        }
        if (send == null) {
            throw new NoSuchElementException("No sendMessage(Component) method on " + target.getClass());
        }

        try {
            Class<?> componentType = send.getParameterTypes()[0];
            Method textFactory = componentType.getMethod("text", String.class);
            textFactory.setAccessible(true);
            Object component = textFactory.invoke(null, text);
            send.setAccessible(true);
            send.invoke(target, component);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Could not send host Component message", e);
        }
    }
}
