package org.helioviewer.jhv.activity;

import java.nio.file.Files;
import java.util.Map;

import org.json.JSONObject;

/**
 * Who is on the other end of a local API connection: the peer's pid from netstat or lsof, the
 * process table from ps, the walk up the parents to the first GUI app (Python's framework bundle and
 * background-only bundles do not count), the label the footer shows, and the driving state picking
 * the peer up when its lookup answers. All from fake tables; nothing here runs netstat, lsof or ps.
 */
public final class DriverPeerCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    private static final String PS = """
              1     0 /sbin/launchd
            500     1 /Applications/Claude.app/Contents/MacOS/Claude
            510   500 /Applications/Claude.app/Contents/Helpers/disclaimer
            520   510 /Users/g/Library/Application Support/Claude/claude-code/2.1/claude.app/Contents/MacOS/claude
            530   520 /bin/zsh
           4123   530 python3
            600     1 /System/Applications/Utilities/Terminal.app/Contents/MacOS/Terminal
            610   600 login
            620   610 -zsh
            630   620 /Library/Frameworks/Python.framework/Versions/3.12/Resources/Python.app/Contents/MacOS/Python
            700     1 /Applications/Visual Studio Code.app/Contents/MacOS/Electron
            710   700 /Applications/Visual Studio Code.app/Contents/Frameworks/Code Helper (Plugin).app/Contents/MacOS/Code Helper (Plugin)
            720   710 node
            800   801 orphan-loop
            801   800 other-loop
            """;

    public static void main(String[] args) throws Exception {
        System.setProperty("user.home", Files.createTempDirectory("hfs-peer").toString());
        org.helioviewer.jhv.app.Platform.init();

        expect("lsof -F: the pid that is not Studio's own", Peer.peerPid("p77\nf12\np4123\nf5\n", 77) == 4123);
        expect("lsof -F: only Studio's own end, or nothing, is no peer", Peer.peerPid("p77\nf12\n", 77) == -1 && Peer.peerPid("", 77) == -1);

        String netstat = """
                Active Internet connections (including servers)
                Proto Recv-Q Send-Q  Local Address          Foreign Address        (state)          rxbytes      txbytes  rhiwat  shiwat          process:pid    state  options
                tcp4       0      0  127.0.0.1.51434        127.0.0.1.51490        ESTABLISHED          120          300  408300  146988            java:77    00002 00000000
                tcp4       0      0  127.0.0.1.51490        127.0.0.1.51434        ESTABLISHED          300          120  408300  146988 Code Helper (Plugin):4123    00002 00000000
                tcp4       0      0  127.0.0.1.1490         127.0.0.1.51434        ESTABLISHED          300          120  408300  146988      python3.12:999    00002 00000000
                """;
        expect("netstat: the process at the client's end, name with spaces", Peer.netstatPid(netstat, 51490, 77) == 4123);
        expect("netstat: a port that only ends the same is not it", Peer.netstatPid(netstat, 490, 77) == -1);
        expect("netstat: Studio's own end is not the peer", Peer.netstatPid(netstat, 51434, 77) == -1);

        Map<Long, Peer.Proc> table = Peer.parsePs(PS);
        expect("ps: every row, names with spaces kept whole", table.size() == 15
                && table.get(710L).comm().endsWith("Code Helper (Plugin)") && table.get(4123L).ppid() == 530);

        expect("bundle of a main executable", "/Applications/Claude.app".equals(Peer.bundleOf("/Applications/Claude.app/Contents/MacOS/Claude")));
        expect("a helper in Contents/Helpers is not a bundle's main executable", Peer.bundleOf("/Applications/Claude.app/Contents/Helpers/disclaimer") == null);
        expect("a nested helper app is not a GUI app", Peer.bundleOf(table.get(710L).comm()) == null);
        expect("Python.app inside Python.framework is not a GUI app", Peer.bundleOf(table.get(630L).comm()) == null);
        expect("a bare name is not a bundle", Peer.bundleOf("python3") == null);

        // claude.app (Claude Code) is background-only: the walk must pass it and reach Claude.app
        java.util.function.Predicate<String> gui = b -> !b.endsWith("/claude.app");
        Peer p = Peer.resolve(4123, table, gui);
        expect("python3 under Claude Code under Claude: " + p, p != null && p.pid() == 4123 && p.process().equals("python3")
                && "Claude".equals(p.app()) && "/Applications/Claude.app".equals(p.appPath()));
        Peer t = Peer.resolve(630, table, gui);
        expect("framework Python in Terminal: " + t, t != null && t.process().equals("Python") && "Terminal".equals(t.app()));
        Peer v = Peer.resolve(720, table, gui);
        expect("node under a VS Code helper reaches VS Code: " + v, v != null && "Visual Studio Code".equals(v.app()));
        Peer o = Peer.resolve(800, table, gui);
        expect("a parent loop ends the walk with no app", o != null && o.app() == null && o.appPath() == null);
        expect("an unknown pid is no peer", Peer.resolve(99999, table, gui) == null);
        Peer self = Peer.resolve(500, table, gui);
        expect("a GUI app calling directly is its own app", self != null && "Claude".equals(self.app()));

        expect("Info.plist: an ordinary app is GUI", Peer.guiInfo(new JSONObject("{\"CFBundleName\":\"Claude\"}")));
        expect("Info.plist: LSBackgroundOnly is not", !Peer.guiInfo(new JSONObject("{\"LSBackgroundOnly\":true}")));
        expect("Info.plist: LSUIElement, as bool or string, is not",
                !Peer.guiInfo(new JSONObject("{\"LSUIElement\":true}")) && !Peer.guiInfo(new JSONObject("{\"LSUIElement\":\"1\"}")));

        expect("label, no header: " + Driver.label("a script", p), Driver.label("a script", p).equals("python3 (Claude, pid 4123)"));
        expect("label, with a header: " + Driver.label("pyheliofits", p), Driver.label("pyheliofits", p).equals("pyheliofits (python3, Claude, pid 4123)"));
        expect("label, no app known", Driver.label("a script", o).equals("orphan-loop (pid 800)"));
        expect("label, nothing known", Driver.label("a script", null).equals("a script"));
        expect("label, SAMP keeps its name", Driver.label("SAMP: ds9", null).equals("SAMP: ds9"));
        expect("header name still parsed: " + Driver.name("heliofits-mcp/1.0; Claude Desktop", ""),
                Driver.name("heliofits-mcp/1.0; Claude Desktop", "").equals("Claude Desktop via heliofits-mcp"));

        Driver.reset();
        Driver.begin(Driver.Kind.OTHER, "a script", "layerAdd", 50001);
        expect("before the lookup answers, the label is the name", Driver.current(System.nanoTime()).label().equals("a script"));
        Driver.resolved(50002, o);
        expect("an answer for another connection changes nothing", Driver.current(System.nanoTime()).peer() == null);
        Driver.resolved(50001, p);
        expect("the answer for this connection names it", Driver.current(System.nanoTime()).label().equals("python3 (Claude, pid 4123)"));
        Driver.end();
        Driver.begin(Driver.Kind.OTHER, "a script", "timeSet", 50003);
        expect("a new connection keeps the last peer until its own lookup answers", p.equals(Driver.current(System.nanoTime()).peer()));
        Driver.end();
        Driver.begin(Driver.Kind.OTHER, "SAMP: ds9", "load", 0);
        expect("SAMP has no peer", Driver.current(System.nanoTime()).peer() == null);
        Driver.end();
        Driver.reset();

        System.out.println(failures == 0 ? "DriverPeerCheck: ok" : "DriverPeerCheck: " + failures + " FAIL");
        System.exit(failures == 0 ? 0 : 1);
    }

}
