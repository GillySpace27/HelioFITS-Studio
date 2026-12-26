package org.helioviewer.jhv.astronomy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import org.helioviewer.jhv.app.AppInit;
import org.helioviewer.jhv.app.Platform;
import org.helioviewer.jhv.io.Directories;
import org.helioviewer.jhv.time.JHVTime;

import spice.basic.CSPICE;

/**
 * SPICE gives the same positions and rotations on every platform.
 *
 * <p>The library is built separately for each one, by different compilers, and a wrong build gives
 * wrong numbers rather than an error. The values below were printed by this check with the x86_64
 * Linux library on 2026-12-26 (run it with the argument "print"). They are a comparison between
 * builds, not a check of the ephemerides themselves.
 */
public final class SpiceReferenceCheck {

    private static final double TOLERANCE = 1e-11; // relative to the vector's length

    // observer, target, frame, UT
    private static final String[][] STATES = {
            {"SUN", "EARTH", "J2000", "2012-07-23T02:36:00"},
            {"SUN", "EARTH", "SOLO_IAU_SUN_2009", "2026-04-02T12:00:00"},
            {"SUN", "SOLO", "SOLO_IAU_SUN_2009", "2024-10-01T00:00:00"},
            {"SUN", "STEREO AHEAD", "SOLO_HCI", "2021-05-01T06:00:00"},
            {"EARTH", "MARS BARYCENTER", "ECLIPJ2000", "2026-12-26T00:00:00"},
    };
    private static final double[][] STATE_VALUES = {
            {110.82792036683792, -172.72424547695138, -74.87853927304194, 8.401944622115121E-5, 4.5945857882941024E-5, 1.9916971751096447E-5},
            {-212.26560694860632, 23.442591347733323, -24.248533171365885, 1.4271735484670245E-4, 0.0013130885273416708, 5.441618368463462E-6},
            {-19.600223923784345, 59.71267595824416, -3.0253158377715885, 1.8202577698186697E-4, 6.308453252948537E-5, 2.9585609076476705E-5},
            {-8.914647896215465, 205.81056416376884, -26.518310874935878, -1.0076089468412016E-4, -4.654519473434085E-6, 7.509142701303787E-7},
            {-192.4301411230663, 75.36154507415851, 11.079545835740918, 3.822263230034095E-5, -3.3402444683737515E-5, 6.810015518948018E-7},
    };
    // from, to, UT
    private static final String[][] ROTATIONS = {
            {"J2000", "SOLO_IAU_SUN_2009", "2026-04-02T12:00:00"},
            {"SOLO_IAU_SUN_2009", "SOLO_HCI", "2012-07-23T02:36:00"},
            {"J2000", "SOLO_SRF", "2024-10-01T00:00:00"},
    };
    private static final double[][] ROTATION_VALUES = {
            {0.3275935612632782, 0.1226608482168853, 0.44037073990949904},
            {1.3722881558005013, 2.7755575615628907E-17, 5.551115123125783E-17},
            {1.5095046781176824, -0.011022517147105188, 0.480677838475017},
    };

    private static int failures;

    public static void main(String[] args) throws Exception {
        System.setProperty("user.home", Files.createTempDirectory("spice-reference-check").toString());
        Platform.init();
        Directories.createPersistentDirs();
        Directories.createCacheDirs();
        AppInit.loadSpice();
        // Not in every build, and it moves the Sun by about 115 km: it replaces the Sun of DE432 with DE440's
        // and leaves the inner planets alone. Unloading a kernel that is not there does nothing.
        CSPICE.unload(Path.of(Directories.dataCacheDir, "outer_planets_de440s.bsp").toString());

        boolean print = args.length > 0 && args[0].equals("print");
        for (int i = 0; i < STATES.length; i++) {
            String[] s = STATES[i];
            double[] v = Spice.getState(s[0], s[1], s[2], new JHVTime(s[3]));
            if (print)
                print(v);
            else {
                compare(String.join(" ", s) + " position", v, STATE_VALUES[i], 0);
                compare(String.join(" ", s) + " velocity", v, STATE_VALUES[i], 3);
            }
        }
        for (int i = 0; i < ROTATIONS.length; i++) {
            String[] r = ROTATIONS[i];
            double[] v = Spice.getRotationEuler(r[0], r[1], new JHVTime(r[2]));
            if (v == null)
                throw new IllegalStateException("no rotation for " + String.join(" ", r));
            if (print)
                print(v);
            else
                compare(String.join(" ", r) + " angles", v, ROTATION_VALUES[i], 0);
        }
        if (failures != 0)
            System.exit(1);
    }

    private static void compare(String what, double[] got, double[] want, int from) {
        double difference = 0, length = 0;
        for (int i = from; i < from + 3; i++) {
            difference = Math.hypot(difference, got[i] - want[i]);
            length = Math.hypot(length, want[i]);
        }
        boolean ok = difference <= TOLERANCE * length;
        System.out.println((ok ? "  ok   " : "  FAIL ") + what + String.format(Locale.ROOT, ": differs by %.1e of its length", difference / length));
        if (!ok)
            failures++;
    }

    private static void print(double[] v) {
        StringBuilder line = new StringBuilder("            {");
        for (int i = 0; i < v.length; i++)
            line.append(i == 0 ? "" : ", ").append(v[i]);
        System.out.println(line.append("},"));
    }

    private SpiceReferenceCheck() {}
}
