import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.MotionEvent;
import java.lang.reflect.Method;

/**
 * Android's own `input swipe <x1> <y1> <x2> <y2> <ms>` (MIT), with one down time for the whole gesture, as a finger's has and
 * as `input` has it itself since Android 10. Before that `input` gives every event a new one, and GeckoView ignores a
 * move or a lift whose down time isn't the touch's (PanZoomController.handleMotionEvent). perfrun.py runs it as adb's shell.
 *
 * After a change here, from this folder, with the Android SDK's android.jar and d8:
 *   javac --release 8 -cp android.jar -d out Swipe.java && d8 --release --min-api 23 --output out out/Swipe.class && mv out/classes.dex swipe.dex
 */
public class Swipe {
    private static final int WAIT_FOR_FINISH = 2;

    public static void main(String[] args) throws Exception {
        float x1 = Float.parseFloat(args[0]), y1 = Float.parseFloat(args[1]);
        float x2 = Float.parseFloat(args[2]), y2 = Float.parseFloat(args[3]);
        int ms = Integer.parseInt(args[4]);
        Class<?> manager = Class.forName("android.hardware.input.InputManager");
        Object input = manager.getMethod("getInstance").invoke(null);
        Method inject = manager.getMethod("injectInputEvent", InputEvent.class, int.class);

        long down = SystemClock.uptimeMillis();
        send(input, inject, MotionEvent.ACTION_DOWN, down, down, x1, y1, 1f);
        for (long now = down; now < down + ms; now = SystemClock.uptimeMillis()) {
            float part = (float) (now - down) / ms;
            send(input, inject, MotionEvent.ACTION_MOVE, down, now, x1 + (x2 - x1) * part, y1 + (y2 - y1) * part, 1f);
        }
        send(input, inject, MotionEvent.ACTION_UP, down, SystemClock.uptimeMillis(), x2, y2, 0f);
    }

    private static void send(Object input, Method inject, int action, long down, long when, float x, float y, float pressure)
            throws Exception {
        MotionEvent event = MotionEvent.obtain(down, when, action, x, y, pressure, 1f, 0, 1f, 1f, 0, 0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        inject.invoke(input, event, WAIT_FOR_FINISH);
    }
}
