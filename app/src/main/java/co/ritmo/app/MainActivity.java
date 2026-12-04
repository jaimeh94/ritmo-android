package co.ritmo.app;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
import android.os.Bundle;
import android.webkit.*;
import android.widget.Toast;
import org.json.*;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {
    private Store store;

    private WebView web;

    static class Store extends SQLiteOpenHelper {
        Store(Context c) { super(c,"ritmo.db",null,2); }
        public void onConfigure(SQLiteDatabase db) { db.setForeignKeyConstraintsEnabled(true); }
        public void onCreate(SQLiteDatabase db) {
            createProfiles(db);
            db.execSQL("CREATE TABLE habits(id INTEGER PRIMARY KEY,name TEXT NOT NULL,start TEXT NOT NULL,end TEXT,frequency TEXT NOT NULL)");
            db.execSQL("CREATE TABLE marks(habit INTEGER REFERENCES habits(id) ON DELETE CASCADE,day TEXT NOT NULL,PRIMARY KEY(habit,day))");
        }
        private void createProfiles(SQLiteDatabase db){ db.execSQL("CREATE TABLE profile_state(part INTEGER PRIMARY KEY, data TEXT NOT NULL)"); }
        public void onUpgrade(SQLiteDatabase db,int oldVersion,int newVersion){ if(oldVersion==1) createProfiles(db); }
    }

    public void onCreate(Bundle state) {
        super.onCreate(state);
        store=new Store(this);
        web=new WebView(this);
        setContentView(web);
        web.setOnApplyWindowInsetsListener((v,i)->{
            v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom()); return i;
        });
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setBlockNetworkLoads(true);
        web.getSettings().setAllowContentAccess(false);
        web.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest req){ return true; }
        });
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Bridge(),"RitmoDB");
        
        web.loadUrl("file:///android_asset/Ritmo.html");
    }
    public final class Bridge {
                @JavascriptInterface public String loadProfiles(){
            StringBuilder result=new StringBuilder();
            try(Cursor rows=store.getReadableDatabase().rawQuery("SELECT data FROM profile_state ORDER BY part",null)){
                while(rows.moveToNext()) result.append(rows.getString(0));
            }
            return result.toString();
        }
        @JavascriptInterface public boolean saveProfiles(String json){
            SQLiteDatabase db=store.getWritableDatabase();
            db.beginTransaction();
            try{
                db.delete("profile_state",null,null);
                for(int start=0;start<json.length();){
                    int end=Math.min(start+32768,json.length());
                    if(end<json.length() && Character.isHighSurrogate(json.charAt(end-1))) end--;
                    db.execSQL("INSERT INTO profile_state VALUES(?,?)",new Object[]{start,json.substring(start,end)});
                    start=end;
                }
                db.setTransactionSuccessful();
                return true;
            }catch(RuntimeException e){return false;}finally{db.endTransaction();}
        }
        @JavascriptInterface public void pickBackup(){
            runOnUiThread(()->startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),2));
        }
        @JavascriptInterface public String read() {
            JSONArray all=new JSONArray();
            SQLiteDatabase db=store.getReadableDatabase();
            try(Cursor rows=db.rawQuery("SELECT id,name,start,end,frequency FROM habits ORDER BY id",null)){
                while(rows.moveToNext()){
                    JSONObject h=new JSONObject().put("name",rows.getString(1)).put("start",rows.getString(2)).put("frequency",rows.getString(4));
                    if(!rows.isNull(3)) h.put("end",rows.getString(3));
                    JSONArray days=new JSONArray();
                    try(Cursor marks=db.rawQuery("SELECT day FROM marks WHERE habit=? ORDER BY day",new String[]{rows.getString(0)})){
                        while(marks.moveToNext()) days.put(marks.getString(0));
                    }
                    all.put(h.put("days",days));
                }
                return all.toString();
            } catch(JSONException e){throw new IllegalStateException(e);}
        }
        @JavascriptInterface public boolean write(String json) {
            SQLiteDatabase db=store.getWritableDatabase();
            db.beginTransaction();
            try {
                JSONArray all=new JSONArray(json);
                db.delete("habits",null,null);
                for(int i=0;i<all.length();i++){
                    JSONObject h=all.getJSONObject(i);
                    ContentValues values=new ContentValues();
                    values.put("name",h.getString("name"));
                    values.put("start",h.getString("start"));
                    if(h.has("end")) values.put("end",h.getString("end"));
                    values.put("frequency",h.optString("frequency","daily"));
                    long id=db.insertOrThrow("habits",null,values);
                    JSONArray days=h.getJSONArray("days");
                    for(int j=0;j<days.length();j++) db.execSQL("INSERT INTO marks VALUES(?,?)",new Object[]{id,days.getString(j)});
                }
                db.setTransactionSuccessful();
                return true;
            } catch(Exception e){return false;} finally {db.endTransaction();}
        }
        @JavascriptInterface public void exportFile(String name,String data){
            if(!name.equals("Aviso-Ritmo.ics")&&!name.equals("Ritmo-historial.csv")&&!name.equals("Ritmo-copia.json"))return;
            runOnUiThread(()->{
                try(java.io.OutputStream temp=openFileOutput("pending-export",MODE_PRIVATE)){temp.write(data.getBytes(StandardCharsets.UTF_8));}catch(Exception e){Toast.makeText(MainActivity.this,"Error al preparar archivo",Toast.LENGTH_LONG).show();return;}
                Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(name.endsWith(".ics")?"text/calendar":name.endsWith(".json")?"application/json":"text/csv").putExtra(Intent.EXTRA_TITLE,name);
                startActivityForResult(intent,1);
            });
        }
    }

    protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==2){
            if(result!=RESULT_OK||data==null||data.getData()==null)return;
            try(java.io.InputStream in=getContentResolver().openInputStream(data.getData());
                java.io.InputStreamReader reader=new java.io.InputStreamReader(in,StandardCharsets.UTF_8)){
                StringBuilder body=new StringBuilder(); char[] buf=new char[8192]; int n;
                while((n=reader.read(buf))!=-1) body.append(buf,0,n);
                web.evaluateJavascript("restoreText("+JSONObject.quote(body.toString())+")",null);
            }catch(Exception e){Toast.makeText(MainActivity.this,"No se pudo leer la copia",Toast.LENGTH_LONG).show();}
            return;
        }
        if(request!=1)return;
        try {
            if(result==RESULT_OK&&data!=null&&data.getData()!=null){
                try(OutputStream out=getContentResolver().openOutputStream(data.getData())){
                    try(java.io.InputStream input=openFileInput("pending-export")){byte[] buf=new byte[8192];int count;while((count=input.read(buf))!=-1)out.write(buf,0,count); }
                }
                Toast.makeText(MainActivity.this,"Archivo guardado",Toast.LENGTH_SHORT).show();
            }
        } catch(Exception e){Toast.makeText(MainActivity.this,"No se pudo guardar el archivo",Toast.LENGTH_LONG).show();}
        finally {deleteFile("pending-export");}
    }
}
