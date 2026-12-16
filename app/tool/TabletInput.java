// Optional Android-shell input probe. This is NOT bundled in the application.
// Compile against android.jar, dex with d8, then invoke via adb app_process.
// Input: JSON array of strokes, each an array of [screenX,screenY] points.
// Injects actual Android stylus MotionEvents into the foreground window.
// These are synthetic events, not evidence of physical S Pen pressure/feel.
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.MotionEvent;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Paths;
import org.json.JSONArray;

public final class TabletInput {
  public static void main(String[] args) throws Exception {
    boolean cancel = args.length == 2 && "--cancel".equals(args[1]);
    if (args.length != 1 && !cancel) throw new IllegalArgumentException("Expected: strokes.json [--cancel]");
    // Android 14+ shell injection does not require an application Context.
    Class<?> cls = Class.forName(android.os.Build.VERSION.SDK_INT >= 34
      ? "android.hardware.input.InputManagerGlobal" : "android.hardware.input.InputManager");
    Object manager = cls.getMethod("getInstance").invoke(null);
    Method inject = cls.getMethod("injectInputEvent", InputEvent.class, int.class);
    JSONArray strokes = new JSONArray(new String(Files.readAllBytes(Paths.get(args[0])), "UTF-8"));
    int events = 0;
    for (int s = 0; s < strokes.length(); s++) {
      JSONArray points = strokes.getJSONArray(s);
      if (points.length() < 2) throw new IllegalArgumentException("Each stroke needs two points");
      long down = SystemClock.uptimeMillis();
      for (int i = 0; i <= points.length(); i++) {
        JSONArray p = points.getJSONArray(Math.min(i, points.length() - 1));
        MotionEvent.PointerProperties properties = new MotionEvent.PointerProperties();
        properties.id = 0;
        properties.toolType = MotionEvent.TOOL_TYPE_STYLUS;
        MotionEvent.PointerCoords coords = new MotionEvent.PointerCoords();
        coords.x = (float) p.getDouble(0);
        coords.y = (float) p.getDouble(1);
        coords.pressure = i == points.length() ? 0 : 0.65f;
        coords.size = 0.02f;
        int action = i == 0 ? MotionEvent.ACTION_DOWN :
          (i == points.length() ? (cancel ? MotionEvent.ACTION_CANCEL : MotionEvent.ACTION_UP) : MotionEvent.ACTION_MOVE);
        MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1,
          new MotionEvent.PointerProperties[]{properties}, new MotionEvent.PointerCoords[]{coords},
          0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0);
        try {
          boolean accepted = (Boolean) inject.invoke(manager, event, 2);
          if (!accepted) throw new IllegalStateException("Input rejected at stroke " + s + " point " + i);
        } finally { event.recycle(); }
        events++;
        SystemClock.sleep(25);
      }
      SystemClock.sleep(80);
    }
    System.out.println("Injected stylus strokes=" + strokes.length() + " events=" + events + " cancelled=" + cancel);
  }
}
