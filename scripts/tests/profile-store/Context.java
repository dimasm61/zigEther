package android.content;
import java.io.File;
public class Context {
    public final SharedPreferences prefs=new SharedPreferences(); public static final int MODE_PRIVATE=0;
    private final File dir;
    public Context(File dir){this.dir=dir;}
    public Context getApplicationContext(){return this;}
    public File getFilesDir(){return dir;}
    public SharedPreferences getSharedPreferences(String k,int m){return prefs;}
}
