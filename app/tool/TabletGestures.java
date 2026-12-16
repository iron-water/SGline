// Local Android-shell test helper, not packaged with SGline. Synthetic touch
// contacts validate Android routing, not physical S Pen/palm ergonomics.
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.MotionEvent;
import java.lang.reflect.Method;

public final class TabletGestures {
  static Object manager;
  static Method inject;
  static long down;
  static void event(int action, float[][] points) throws Exception {
    MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[points.length];
    MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[points.length];
    for (int i = 0; i < points.length; i++) {
      properties[i] = new MotionEvent.PointerProperties();
      properties[i].id = i;
      properties[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
      coords[i] = new MotionEvent.PointerCoords();
      coords[i].x = points[i][0]; coords[i].y = points[i][1];
      coords[i].pressure = .5f; coords[i].size = .01f;
      coords[i].touchMajor = 5; coords[i].touchMinor = 5;
    }
    MotionEvent e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
      points.length, properties, coords, 0, 0, 1, 1, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
    try { if (!(Boolean) inject.invoke(manager, e, 2)) throw new IllegalStateException("Rejected touch"); }
    finally { e.recycle(); }
  }
  public static void main(String[] args) throws Exception {
    if (args.length < 3) throw new IllegalArgumentException("count factor repetitions [centerX centerY]");
    int count = Integer.parseInt(args[0]);
    float factor = Float.parseFloat(args[1]);
    int repetitions = Integer.parseInt(args[2]);
    float cx = args.length > 3 ? Float.parseFloat(args[3]) : 900;
    float cy = args.length > 4 ? Float.parseFloat(args[4]) : 1100;
    // Android 14+ moved shell-friendly injection to InputManagerGlobal;
    // InputManager.getInstance() can require a non-null application context.
    Class<?> cls = Class.forName(android.os.Build.VERSION.SDK_INT >= 34
      ? "android.hardware.input.InputManagerGlobal" : "android.hardware.input.InputManager");
    manager = cls.getMethod("getInstance").invoke(null);
    inject = cls.getMethod("injectInputEvent", InputEvent.class, int.class);
    for (int r = 0; r < repetitions; r++) {
      float[][] start = new float[count][2];
      for (int i = 0; i < count; i++) {
        double angle = 2 * Math.PI * i / count;
        start[i][0] = cx + (float)Math.cos(angle) * 220;
        start[i][1] = cy + (float)Math.sin(angle) * 220;
      }
      down = SystemClock.uptimeMillis();
      for (int n = 1; n <= count; n++) {
        float[][] p = java.util.Arrays.copyOf(start, n);
        event(n == 1 ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_POINTER_DOWN | ((n-1)<<8), p);
        SystemClock.sleep(30);
      }
      float[][] end = start;
      for (int step = 1; step <= 60; step++) {
        float t = 1 + (factor - 1) * step / 60;
        end = new float[count][2];
        for (int i = 0; i < count; i++) {
          end[i][0] = cx + (start[i][0] - cx) * t;
          end[i][1] = cy + (start[i][1] - cy) * t;
        }
        event(MotionEvent.ACTION_MOVE, end);
        SystemClock.sleep(16);
      }
      for (int n = count; n >= 1; n--) {
        event(n == 1 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_POINTER_UP | ((n-1)<<8),
          java.util.Arrays.copyOf(end, n));
      }
      SystemClock.sleep(200);
    }
    System.out.println("Synthetic touch completed: contacts="+count+" repetitions="+repetitions);
  }
}
