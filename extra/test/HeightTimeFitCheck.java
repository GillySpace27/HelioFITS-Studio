package org.helioviewer.jhv.movie;

import java.nio.file.Files;
import java.nio.file.Path;

import org.helioviewer.jhv.metadata.SkyGeometry;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * HS-14: the height-time fit. Exact data gives back its own line and zero uncertainty; noisy data
 * gives what numpy.linalg.lstsq and s^2 (X^T X)^-1 give (timeheight-expected.json, written by
 * extra/tools/make_timeheight_fixtures.py); too few points give no fit.
 */
public class HeightTimeFitCheck {

    private static int failed;

    public static void main(String[] args) throws Exception {
        double[] t = {0, 600, 1200, 1800};
        double[] h = new double[t.length];
        for (int i = 0; i < t.length; i++)
            h[i] = 1.5 + 5e-4 * t[i];
        TimeHeight.HeightFit lin = TimeHeight.fit(t, h, 1);
        check(lin != null && Math.abs(lin.v() - 5e-4) < 1e-15 && lin.sigmaV() < 1e-12, "exact line: v = 5e-4 R_sun/s, sigma 0 (got " + lin + ")");
        check(lin != null && Math.abs(lin.velocityKms(SkyGeometry.NOMINAL_RSUN_KM) - 347.85) < 1e-9,
                "5e-4 R_sun/s at 695700 km is 347.85 km/s (got " + (lin == null ? null : lin.velocityKms(SkyGeometry.NOMINAL_RSUN_KM)) + ")");
        for (int i = 0; i < t.length; i++)
            h[i] = 2 + 1e-4 * t[i] + 0.5 * 3e-7 * t[i] * t[i];
        TimeHeight.HeightFit quad = TimeHeight.fit(t, h, 2);
        check(quad != null && Math.abs(quad.a() - 3e-7) < 1e-15 && Math.abs(quad.v() - (1e-4 + 3e-7 * 900)) < 1e-12,
                "exact parabola: a = 3e-7 R_sun/s^2, v at the mean time 900 s = 3.7e-4 (got " + quad + ")");
        check(TimeHeight.fit(new double[]{0, 1}, new double[]{1, 2}, 2) == null, "two points give no quadratic");
        check(TimeHeight.fit(new double[]{5, 5, 5}, new double[]{1, 2, 3}, 1) == null, "points all at one time give no fit");

        JSONArray cases = new JSONObject(Files.readString(Path.of("extra/test/data/timeheight-expected.json"))).getJSONArray("fits");
        for (int i = 0; i < cases.length(); i++) {
            JSONObject c = cases.getJSONObject(i);
            TimeHeight.HeightFit f = TimeHeight.fit(arr(c.getJSONArray("t")), arr(c.getJSONArray("h")), c.getInt("order"));
            String name = "case " + i + " (order " + c.getInt("order") + ")";
            if (f == null) {
                check(false, name + ": no fit");
                continue;
            }
            close(name + " t0", f.t0(), c.getDouble("t0"));
            close(name + " h0", f.h0(), c.getDouble("h0"));
            close(name + " v", f.v(), c.getDouble("v"));
            close(name + " a", f.a(), c.getDouble("a"));
            close(name + " sigma h0", f.sigmaH0(), c.getDouble("sigmaH0"));
            close(name + " sigma v", f.sigmaV(), c.getDouble("sigmaV"));
            if (c.isNull("sigmaA"))
                check(Double.isNaN(f.sigmaA()), name + " sigma a is NaN for a line");
            else
                close(name + " sigma a", f.sigmaA(), c.getDouble("sigmaA"));
            close(name + " rms", f.rms(), c.getDouble("rms"));
        }
        if (failed > 0) {
            System.out.println("HeightTimeFitCheck: " + failed + " failed");
            System.exit(1);
        }
    }

    private static double[] arr(JSONArray a) {
        double[] out = new double[a.length()];
        for (int i = 0; i < out.length; i++)
            out[i] = a.getDouble(i);
        return out;
    }

    private static void close(String what, double got, double want) {
        check(Math.abs(got - want) <= 1e-9 * Math.max(Math.abs(want), 1e-30) || got == want,
                what + ": decoded " + got + ", expected " + want);
    }

    private static void check(boolean ok, String what) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failed++;
    }
}
