package org.helioviewer.jhv.app;

/**
 * ARM64 Linux is accepted when this build carries its libraries (extra/linux-arm64), and otherwise
 * refused in words that name the package to use. x86_64 Linux keeps its own folder either way.
 */
public class PlatformLinuxArmCheck {
    public static void main(String[] args) {
        String os = System.getProperty("os.name"), arch = System.getProperty("os.arch");
        boolean bundled = Platform.class.getResource("/jhv/linux-arm64/libJNISpice.so") != null;
        boolean onArm = "Linux".equals(os) && "aarch64".equals(arch);
        int fail = 0;
        try {
            System.setProperty("os.name", "Linux");
            System.setProperty("os.arch", "aarch64");
            try {
                Platform.init();
                boolean ok = bundled && "/jhv/linux-arm64/".equals(Platform.getResourceDir());
                System.out.println((ok ? "  ok   " : "  FAIL ") + "Linux aarch64, libraries bundled: resolves to " + Platform.getResourceDir());
                if (!ok) fail++;
            } catch (IllegalStateException e) {
                boolean said = !bundled && e.getMessage().contains("ARM64") && e.getMessage().contains("-linux-arm64.tar.gz");
                System.out.println((said ? "  ok   " : "  FAIL ") + "Linux aarch64, no libraries: refused with " + e.getMessage());
                if (!said) fail++;
            }
            if (onArm && !bundled) {
                System.out.println("  FAIL this is an ARM64 Linux machine and the build has no libraries for it");
                fail++;
            }
            System.setProperty("os.arch", "amd64");
            try {
                Platform.init();
                boolean ok = "/jhv/linux-amd64/".equals(Platform.getResourceDir());
                System.out.println((ok ? "  ok   " : "  FAIL ") + "Linux amd64 still resolves to linux-amd64");
                if (!ok) fail++;
            } catch (IllegalStateException e) {
                System.out.println("  FAIL Linux amd64 refused: " + e.getMessage());
                fail++;
            }
        } finally {
            System.setProperty("os.name", os);
            System.setProperty("os.arch", arch);
        }
        System.exit(fail == 0 ? 0 : 1);
    }
}
