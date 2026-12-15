package io.github.dimasm61.zigether;

import android.content.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

// Standalone host test. The preference fixture publishes to memory before reporting disk failure.
public class StoreContract {
    static void check(boolean ok, String why) { if (!ok) throw new AssertionError(why); }
    public static void main(String[] args) throws Exception {
        Context c = new Context(new File(args[0]));
        Profiles.seedFirstProfile(c);
        Profile a = Profiles.active(c);
        File old = new File(Profiles.certsRoot(c), "p2/key.pem");
        old.getParentFile().mkdirs(); Files.write(old.toPath(), new byte[]{1,2});
        a.keyPath = old.getPath(); a.name = "p2";
        check(Profiles.save(c,a), "legacy seed");
        Profile b = Profiles.duplicate(c,a.id);
        check(b != null && !a.keyPath.equals(b.keyPath), "independent duplicate");
        long rev = Profiles.revision(c,a.id);
        File key = PemFiles.stage(c.getFilesDir(),new ByteArrayInputStream(new byte[]{3}));
        File cert = PemFiles.stage(c.getFilesDir(),new ByteArrayInputStream(new byte[]{4}));
        Profile edit = Profiles.load(c,a.id); edit.server = "changed";
        File missing = new File(c.getFilesDir(), "not-picked");
        check(!Profiles.commitDraft(c,edit,rev,cert,missing), "partial publish accepted");
        check(cert.exists() && !missing.exists() && old.exists(), "partial rollback invented an empty PEM");
        SeVpnService.owner = a.id;
        check(!Profiles.commitDraft(c,edit,rev,cert,key), "live profile writable");
        SeVpnService.owner = "";
        c.prefs.failNext = true;
        check(!Profiles.commitDraft(c,edit,rev,cert,key), "disk failure reported");
        check(Profiles.revision(c,a.id)==rev && Profiles.load(c,a.id).server.isEmpty(), "failed write changed visible revision or fields");
        check(cert.exists() && key.exists() && old.exists(), "failure lost draft or old bytes");
        check(Profiles.commitDraft(c,edit,rev,cert,key), "retry");
        check(!Profiles.saveIfCurrent(c,a,rev), "stale tab accepted");
        check(Arrays.equals(Files.readAllBytes(new File(Profiles.load(c,a.id).keyPath).toPath()), new byte[]{3}), "published key");
        check(!old.exists() && Arrays.equals(Files.readAllBytes(new File(b.keyPath).toPath()),new byte[]{1,2}), "duplicate ownership");
        Profile auto = Profiles.load(c,b.id); auto.autoconnect = true; check(Profiles.save(c,auto), "first autostart");
        long oldB = Profiles.revision(c,b.id);
        edit = Profiles.load(c,a.id); edit.autoconnect = true;
        check(Profiles.saveIfCurrent(c,edit,edit.storedRevision), "switch autostart");
        check(!Profiles.load(c,b.id).autoconnect && Profiles.revision(c,b.id)!=oldB, "other autostart not atomically invalidated");
        c.prefs.failNext = true; Profiles.delete(c,b.id);
        check(Profiles.ids(c).contains(b.id) && new File(b.keyPath).exists(), "failed delete changed store");
        oldB = Profiles.revision(c,b.id);
        Profiles.delete(c,b.id);
        check(!Profiles.save(c,b), "deleted id resurrected by direct writer");
        Profile replacement = Profiles.create(c);
        check(b.id.equals(replacement.id) && !Profiles.saveIfCurrent(c,b,oldB), "id reuse");
        Profiles.setActive(c,a.id); c.prefs.failNext=true;
        Profiles.setActive(c,b.id);
        check(a.id.equals(Profiles.activeId(c)), "failed selection changed active id");
        c.prefs.failNext=true;
        check(Profiles.create(c)==null && Profiles.count(c)==2, "failed create published");
        // Old installations could point both profiles at the same name-based directory.
        Files.write(old.toPath(), new byte[]{8});
        c.prefs.edit().putString(a.id+".keyPath",old.getPath()).putString(b.id+".keyPath",old.getPath()).commit();
        Profiles.migratePemPaths(c);
        String first=Profiles.load(c,a.id).keyPath, second=Profiles.load(c,b.id).keyPath;
        check(!first.equals(second) && !old.exists(), "shared legacy file not split");
        check(Profiles.delete(c,a.id) && Files.readAllBytes(new File(second).toPath())[0]==8, "delete damaged migrated sibling");
        Profile tab1 = Profiles.load(c,b.id), tab2 = tab1.snapshot();
        tab1.server = "first.invalid"; tab2.server = "second.invalid";
        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        boolean[] won = new boolean[2]; Thread[] writers = new Thread[2];
        Profile[] tabs = {tab1,tab2};
        for (int i=0;i<2;i++) { final int slot=i; writers[i] = new Thread(() -> {
            try { go.await(); } catch (InterruptedException stopped) { return; }
            won[slot] = Profiles.saveIfCurrent(c,tabs[slot],tabs[slot].storedRevision);
        }); writers[i].start(); }
        go.countDown(); for (Thread writer : writers) writer.join();
        check(won[0]!=won[1] && Profiles.load(c,b.id).server.equals(tabs[won[0]?0:1].server), "two stale tabs both won or wrong fields stored");
        System.out.println("Profile store contract: PASS");
    }
}
class LogSink { static void i(String k,String s){} static void w(String k,String s){} }
class AppPrefs { static String H_SERVER="",H_HUB="",H_IP="",H_MASK="",H_GW="",H_DNS=""; static void ensureInit(Context c){} static void remember(Context c,String k,String v){} }
class R { static class string {static int prof_name_bad=1, prof_name_taken=2;} }
class SeVpnService {static boolean busy(){return !owner.isEmpty();} static String owner=""; static String profileId(){return owner;}}
