package dev.peanuts.app;

/** SaveNotice on the JVM, driven by packer/tests/test_android_savenotice.py: "text &lt;errno&gt;" prints the notice */
public final class SaveNoticeJvmTest {
    public static void main(String[] a) {
        if (!a[0].equals("text")) throw new IllegalArgumentException(a[0]);
        System.out.println(SaveNotice.text(Integer.parseInt(a[1])));
    }
}
