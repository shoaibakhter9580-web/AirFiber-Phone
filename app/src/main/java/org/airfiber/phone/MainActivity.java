package org.airfiber.phone;
import android.app.Activity;
import android.os.Bundle;
import android.Manifest;
import android.content.pm.PackageManager;
import android.provider.ContactsContract;
import android.database.Cursor;
import android.widget.*;
import android.graphics.Color;
import android.text.*;
import android.view.*;
public class MainActivity extends Activity {
 LinearLayout root, body; EditText search; String number="";
 public void onCreate(Bundle b){super.onCreate(b); root=new LinearLayout(this);root.setOrientation(1);root.setPadding(16,24,16,24);root.setBackgroundColor(0xffeeeeee);setContentView(root);
 search=new EditText(this);search.setSingleLine(true);search.setHint("Search contacts");root.addView(search);
 body=new LinearLayout(this);body.setOrientation(1);root.addView(body,new LinearLayout.LayoutParams(-1,0,1));
 LinearLayout nav=new LinearLayout(this);root.addView(nav);for(String s:new String[]{"Home","Contacts","Keypad"}){Button v=new Button(this);v.setText(s);nav.addView(v,new LinearLayout.LayoutParams(0,-2,1));v.setOnClickListener(w->{if(s.equals("Contacts"))contacts();else if(s.equals("Keypad"))keypad();else home();});}
 search.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int a,int c,int f){}public void onTextChanged(CharSequence s,int a,int b,int c){contacts();}public void afterTextChanged(Editable e){}});home();}
 void label(LinearLayout l,String s){TextView t=new TextView(this);t.setText(s);t.setTextSize(18);t.setPadding(16,20,16,20);l.addView(t);}
 void home(){body.removeAllViews();label(body,"Favorites");label(body,"No call history yet");label(body,"Offline • SIP engine not implemented");}
 void contacts(){body.removeAllViews();if(checkSelfPermission(Manifest.permission.READ_CONTACTS)!=PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{Manifest.permission.READ_CONTACTS},1);return;}ScrollView scroll=new ScrollView(this);LinearLayout list=new LinearLayout(this);list.setOrientation(1);scroll.addView(list);body.addView(scroll);String q=search.getText().toString().toLowerCase(java.util.Locale.ROOT);try(Cursor c=getContentResolver().query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,new String[]{"display_name","data1"},null,null,"display_name ASC")){if(c!=null)while(c.moveToNext()){String n=c.getString(0),p=c.getString(1);if((n+" "+p).toLowerCase(java.util.Locale.ROOT).contains(q)){Button v=new Button(this);v.setText(n+"\n"+p);list.addView(v);v.setOnClickListener(w->{number=p;keypad();});}}}}
 public void onRequestPermissionsResult(int r,String[] p,int[] g){super.onRequestPermissionsResult(r,p,g);if(r==1&&g.length>0&&g[0]==PackageManager.PERMISSION_GRANTED)contacts();}
 void keypad(){body.removeAllViews();EditText display=new EditText(this);display.setInputType(3);display.setText(number);body.addView(display);for(String row:new String[]{"123","456","789","*0#"}){LinearLayout line=new LinearLayout(this);body.addView(line);for(char ch:row.toCharArray()){Button b=new Button(this);b.setText(""+ch);line.addView(b,new LinearLayout.LayoutParams(0,-2,1));b.setOnClickListener(v->display.append(""+ch));}}Button del=new Button(this);del.setText("Delete");body.addView(del);del.setOnClickListener(v->{int n=display.length();if(n>0)display.getText().delete(n-1,n);});label(body,"Calling unavailable in this prototype");}
}