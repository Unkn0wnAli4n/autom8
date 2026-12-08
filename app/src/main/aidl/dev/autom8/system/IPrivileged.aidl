package dev.autom8.system;
import android.view.Surface;
interface IPrivileged {
    String perform(String operation, String arguments) = 0;
    /** Creates a hidden display drawing into [surface]; returns its display id. */
    int createDisplay(in Surface surface, int width, int height, int dpi) = 1;
    void releaseDisplay(int displayId) = 2;
    /** Fixed input operations on a hidden display: tap, swipe, text, key, launch. */
    String displayInput(int displayId, String operation, String arguments) = 3;
    void destroy() = 16777114;
}
