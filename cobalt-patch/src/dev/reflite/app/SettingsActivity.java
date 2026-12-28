package dev.reflite.app;
import android.app.Activity;
import android.os.Bundle;
import android.graphics.Color;
import android.widget.TextView;
import android.view.Gravity;
public final class SettingsActivity extends Activity {
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        TextView t=new TextView(this);
        t.setText("Reflite Settings");
        t.setTextColor(Color.WHITE);
        t.setTextSize(24);
        t.setGravity(Gravity.CENTER);
        t.setBackgroundColor(0xff182935);
        setContentView(t);
        if(getApplication() instanceof PatchApplication){
            t.post(()->((PatchApplication)getApplication()).showSettings(this));
        }else{t.setText("Reflite Settings unavailable");}
    }
}
