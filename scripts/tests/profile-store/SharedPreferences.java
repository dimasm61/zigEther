package android.content;
import java.util.*;
public class SharedPreferences {
    Map<String,Object> data=new HashMap<>(); public boolean failNext;
    public Map<String,?> getAll(){return new HashMap<>(data);}
    public boolean contains(String k){return data.containsKey(k);}
    public String getString(String k,String v){return (String)data.getOrDefault(k,v);}
    public long getLong(String k,long v){return (Long)data.getOrDefault(k,v);}
    public int getInt(String k,int v){return (Integer)data.getOrDefault(k,v);}
    public boolean getBoolean(String k,boolean v){return (Boolean)data.getOrDefault(k,v);}
    public Editor edit(){return new Editor();}
    public class Editor {
        Map<String,Object> changes=new HashMap<>();
        public Editor putString(String k,String v){changes.put(k,v);return this;}
        public Editor putLong(String k,long v){changes.put(k,v);return this;}
        public Editor putBoolean(String k,boolean v){changes.put(k,v);return this;}
        public Editor putInt(String k,int v){changes.put(k,v);return this;}
        public Editor remove(String k){changes.put(k,null);return this;}
        public void apply(){commit();}
        public boolean commit(){changes.forEach((k,v)->{if(v==null)data.remove(k);else data.put(k,v);});boolean ok=!failNext;failNext=false;return ok;}
    }
}
