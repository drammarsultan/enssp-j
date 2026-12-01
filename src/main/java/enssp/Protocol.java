package enssp;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Binary message format between the controller and the {@link Worker} process. */
final class Protocol {

    static final int EXEC = 1;
    static final int PURITY = 2;
    static final int SET_OBSERVERS = 3;
    static final int QUIT = 0;

    private Protocol() {}

    static void writeString(DataOutputStream out, String s) throws IOException {
        byte[] b = (s == null ? "" : s).getBytes(StandardCharsets.UTF_8);
        out.writeInt(b.length);
        out.write(b);
    }

    static String readString(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > (64 << 20)) throw new IOException("corrupt message (string length " + n + ")");
        byte[] b = new byte[n];
        in.readFully(b);
        return new String(b, StandardCharsets.UTF_8);
    }

    static void writeEvent(DataOutputStream out, Event e) throws IOException {
        out.writeBoolean(e.isConstructor());
        writeString(out, e.signature());
        writeString(out, e.key());
        writeString(out, e.name());
        writeString(out, e.declaringClass());
        writeString(out, e.argsText());
        out.writeBoolean(e.observerCandidate());
    }

    static Event readEvent(DataInputStream in, int index) throws IOException {
        boolean ctor = in.readBoolean();
        Event e = new Event(index, ctor, readString(in), readString(in), readString(in), readString(in), readString(in));
        return e.observerCandidate(in.readBoolean());
    }
}
