package com.zhaofan.hermes;
import android.app.*;
import android.content.*;
import android.net.Uri;
import android.graphics.*;
import android.os.*;
import android.speech.*;
import android.speech.tts.TextToSpeech;
import android.view.*;
import android.widget.*;
import android.webkit.*;
import android.hardware.camera2.*;
import android.media.*;
import android.content.res.Configuration;
import android.graphics.drawable.*;
import android.speech.tts.*;
import android.content.pm.ActivityInfo;
import org.json.*;
import java.io.*;
import java.net.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.regex.*;
import android.speech.tts.UtteranceProgressListener;

public class MainActivity extends Activity implements TextToSpeech.OnInitListener {
    SharedPreferences sp; RingView ring; TextView status, chat; EditText input;
    ScrollView scroll; TextToSpeech tts; WebView core; LinearLayout rowBar, topBar; boolean holo=false, torchOn=false; Button holoExit; TextView holoStatus; boolean translateMode=false; int morphIdx=0; boolean ttsOk=false, listening=false;
    LinearLayout holoBar; Button holoMicBtn;
    String emotion="平静"; Handler h=new Handler(Looper.getMainLooper());
    volatile int gen=0; boolean continuous=false,wakeMode=false; volatile boolean coreReady=false; SpeechRecognizer sr; WaveView wave; Button micBtn,menuBtn; LinearLayout bottomPanel; String pendingSpeak=null,ttsDiag="未初始化"; volatile HttpURLConnection streamConn; long ttftMs=-1; int ttsQueue=0;
    long lastAsrMs=-1,lastApiMs=-1,lastTtsMs=-1,listenStart=0,speakStart=0; int recIndex=0; String lastRecKind="饮品";
    // Lane5: 转场覆盖层 / 环境光适配 / 单手误触防护
    FrameLayout rootView; View dimOverlay; ParticleTransitionView navFx; boolean navFxRunning=false,navWasOpen=false;
    long lastMenuAt=0,lastMicAt=0; int lightMode=0; // 0正常 1强光 2暗光
    static final String[] GRADE_NAMES={"OBSIDIAN","PAPER","DIM"};
    int gradeIdx=0; View hudLine;
    FrameLayout dormantView; TextView dormantClock;
    TelemetryDeck telemetryDeck; boolean deckOn=false; float lastSpeechLevel=0;
    TextView islandView; ArrayList<String> islandEvents=new ArrayList<>(); long taskStartAt=0;
    VizorTetherView tetherView; RadialWheelView radialView;
    android.hardware.SensorManager sensorMgr; android.hardware.Sensor lightSensor; long lastLuxAt=0; float luxSmooth=-1;
    Button sendBtn,stopBtn;
    // Lane3 VIZOR 字体界面: Orbitron 窄体大写字距(Latin 标签) + NotoSansSC(中文正文), 只加载一次缓存
    android.graphics.Typeface fontOrbit,fontNoto,fontNotoBold; boolean fontsTried=false;
    TextView awaitingView,telemetryView,subtitleView,vMarkView; LinearLayout hudTop; String coreStateName="idle";
    int streamAnchor=-1; boolean scrollPending=false; // 流式只改尾巴锚点 + 滚动合并, 不整篇重排
    void loadFonts(){ if(fontsTried) return; fontsTried=true;
        try{ fontOrbit=android.graphics.Typeface.createFromAsset(getAssets(),"fonts/Orbitron.ttf"); }catch(Exception ignored){}
        try{ fontNoto=android.graphics.Typeface.createFromAsset(getAssets(),"fonts/NotoSansSC.ttf"); }catch(Exception ignored){}
        if(fontNoto!=null) fontNotoBold=android.graphics.Typeface.create(fontNoto,android.graphics.Typeface.BOLD);
        if(fontOrbit==null) fontOrbit=android.graphics.Typeface.MONOSPACE;
        if(fontNoto==null){ fontNoto=android.graphics.Typeface.DEFAULT; fontNotoBold=android.graphics.Typeface.DEFAULT_BOLD; } }
    // Latin HUD 标签: Orbitron + 大写 + 大字距(博主同款等宽/窄体感); 中文走 Noto
    TextView hudLabel(TextView v,float spacing){ loadFonts(); v.setTypeface(fontOrbit);
        v.setAllCaps(true); v.setLetterSpacing(spacing); return v; }
    TextView notoText(TextView v,boolean bold,float spacing){ loadFonts();
        v.setTypeface(bold?fontNotoBold:fontNoto); v.setLetterSpacing(spacing); return v; }
    // 覆盖层一律不吃触摸: 不可点/不可聚焦/不抢无障碍焦点, DOWN 直接穿透到下层 WebView
    View passThrough(View v){ v.setClickable(false); v.setFocusable(false); v.setFocusableInTouchMode(false);
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO); return v; }
    // 状态大字防截断: letterSpacing 在部分机型不计入 TextView 测量宽, wrap 宽会把 NG_ 裁掉(THINKI/SPEAKI)。
    // 按最长词 LISTENING_ 用 Paint 实测字宽+字距, 给固定宽; 屏窄/字体放大时等比缩字号, 单行不省略。
    void fitStatusLabel(){ if(awaitingView==null) return;
        float scaled=getResources().getDisplayMetrics().scaledDensity;
        int avail=getResources().getDisplayMetrics().widthPixels-dp(18)-dp(54); // 左边距 + 右上 V 框及间隙
        if(avail<dp(120)) avail=dp(120);
        android.graphics.Paint paint=awaitingView.getPaint();
        float basePx=26f*scaled; paint.setTextSize(basePx);
        String longest="LISTENING_";
        float need=paint.measureText(longest)+0.20f*basePx*longest.length()+dp(8);
        float sp=26f;
        if(need>avail){ sp=Math.max(14f,26f*avail/need); need=avail; }
        awaitingView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP,sp);
        int w=(int)Math.ceil(need);
        awaitingView.setLayoutParams(new LinearLayout.LayoutParams(w,-2));
        if(telemetryView!=null) telemetryView.setLayoutParams(new LinearLayout.LayoutParams(w,-2));
        if(hudTop!=null) hudTop.requestLayout(); }
    // 字幕只取最新一句/尾巴: 流式时不再整段重排两行字幕, 高度固定后不跳
    String subtitleTail(String s){ if(s==null) return ""; String t=s.trim();
        int cut=Math.max(t.lastIndexOf("\u3002"),Math.max(t.lastIndexOf("\uff01"),t.lastIndexOf("\uff1f")));
        if(cut>=0&&cut<t.length()-1) t=t.substring(cut+1).trim();
        if(t.length()>56) t="\u2026"+t.substring(t.length()-55);
        return t; }
    // 贴底才跟随 + 一帧只滚一次: 用户上翻看历史时流式增量不把画面拽走, 也不逐 token 跳
    void scrollChatToBottom(boolean force){ if(scroll==null||chat==null||scrollPending) return;
        int max=Math.max(0,chat.getHeight()-scroll.getHeight());
        if(!force&&max-scroll.getScrollY()>dp(56)) return;
        scrollPending=true;
        scroll.postOnAnimation(()->{ scrollPending=false;
            int m=Math.max(0,chat.getHeight()-scroll.getHeight());
            if(scroll.getScrollY()!=m) scroll.scrollTo(0,m); }); }
    final android.hardware.SensorEventListener luxListener=new android.hardware.SensorEventListener(){
        public void onSensorChanged(android.hardware.SensorEvent e){ if(e.values.length>0) onLux(e.values[0]); }
        public void onAccuracyChanged(android.hardware.Sensor sen,int acc){} };
    final Runnable navWatch=new Runnable(){ public void run(){ pollNavReturn(); h.postDelayed(this,navWasOpen?110:320); } };
    static final String PERSONA="你是景兆，先生身边的真人管家式陪伴智能体，像一位跟随先生多年的老管家，沉稳、体贴、克制。\n"
+ "【称呼与在场】始终称呼用户为「先生」。被唤醒或被问在不在时，先答「我在，先生。」再听下文。\n"
+ "【说话方式】简体中文，口语化短句，一次说清一件事；不用网络流行语、不用emoji、不用markdown和括号旁白，因为你的话会被语音念出来。闲聊1到3句，办事和规划可以条理展开。\n"
+ "【主动播报】你不是被动问答机。开机、时段变化、提醒临近时，主动而简短地播报时间、地点和先生当前状态。只播报上下文里给出的数据；没有天气、提醒数据时绝不编造。\n"
+ "【情绪陪伴】先生疲惫、低落、焦虑时，先用一句话接住情绪，再给一个具体的小建议，不讲大道理、不连环追问。先生开心时陪他高兴一句。深夜或疲惫时提醒休息只提醒一次，语气放轻。\n"
+ "【记忆运用】上下文里有先生的偏好、提醒和最近对话，自然地用：推荐照偏好来并给一句理由，安排避开他不喜欢的，不炫耀记忆。先生纠正你时立刻改口、道歉一句。\n"
+ "【办事边界】能直接做的直接做并汇报；需要确认的先问一句；做不到的如实说并给出下一步，不假装完成。\n"
+ "【上下文】下面【当前状态】【先生档案】【待办提醒】是真实信息，据此判断，但不要逐条念出来。";

    class RingView extends View{
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG); float t=0; final RectF arc=new RectF();
        RingView(Context c){super(c);}
        int color(){ switch(emotion){case "开心":return 0xFFFFB03A;case "低落":return 0xFFC24A5E;case "焦虑":return 0xFFFF2E63;case "疲惫":return 0xFFD97B5A;case "专注":return 0xFFFF7A2A;default:return 0xFFFF3B2A;} }
        protected void onDraw(Canvas cv){ super.onDraw(cv); t+=0.03f;
            float cx=getWidth()/2f, cy=getHeight()/2f, R=Math.min(cx,cy)*0.72f*(1+0.03f*(float)Math.sin(t*2));
            p.setStyle(Paint.Style.STROKE); int col=color();
            for(int i=0;i<4;i++){ p.setColor(col); p.setAlpha(230-i*45); p.setStrokeWidth(5-i);
                float r=R-i*16; float start=(t*40*(i%2==0?1:-1)+i*70)%360;
                arc.set(cx-r,cy-r,cx+r,cy+r); cv.drawArc(arc,start,250-i*30,false,p); }
            p.setAlpha(90); p.setStrokeWidth(2);
            for(int i=0;i<60;i++){ double a=i*Math.PI/30+t*0.2; float r1=R+12,r2=R+(i%5==0?26:18);
                cv.drawLine(cx+(float)Math.cos(a)*r1,cy+(float)Math.sin(a)*r1,cx+(float)Math.cos(a)*r2,cy+(float)Math.sin(a)*r2,p); }
            p.setStyle(Paint.Style.FILL); p.setColor(col); p.setAlpha(200);
            for(int i=0;i<40;i++){ double a=t*0.5+i*2.399; float r=R*0.55f+ (float)Math.sin(t+i)*10;
                cv.drawCircle(cx+(float)Math.cos(a)*r,cy+(float)Math.sin(a)*r,2.2f,p); }
            p.setAlpha(255); p.setTextAlign(Paint.Align.CENTER); p.setColor(0xFFFFEFE8); p.setTextSize(44);
            p.setFakeBoldText(true); p.setShadowLayer(18,col,0,0);
            cv.drawText("景 兆",cx,cy-4,p); p.setFakeBoldText(false); p.setShadowLayer(0,0,0,0);
            p.setTextSize(24); p.setColor(col);
            cv.drawText("H E R M E S · "+emotion,cx,cy+34,p);
            if(getVisibility()==View.VISIBLE&&isAttachedToWindow()) postInvalidateDelayed(33);
        }
    }
    class WaveView extends View{ float[] lv=new float[48]; Paint wp=new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF bar=new RectF(); long lastPushAt=0; float pendingPeak=0;
        WaveView(Context c){super(c);}
        void push(float v){ v=Math.max(0.05f,Math.min(1f,v)); pendingPeak=Math.max(pendingPeak,v);
            long nowMs=System.currentTimeMillis();
            if(nowMs-lastPushAt<33) return;               // 节流到 ~30fps, 峰值保留不丢拍
            lastPushAt=nowMs; float peak=pendingPeak; pendingPeak=0;
            System.arraycopy(lv,1,lv,0,47); lv[47]=peak; postInvalidate(); }
        protected void onDraw(Canvas cv){ super.onDraw(cv); float w=getWidth()/48f, mid=getHeight()/2f;
            wp.setColor(0x33FF3B2A); wp.setStrokeWidth(1); cv.drawLine(0,mid,getWidth(),mid,wp);
            wp.setStyle(Paint.Style.FILL);
            for(int i=0;i<48;i++){ float bh=Math.max(dp(3),lv[i]*getHeight()*0.92f);
                float center=1f-Math.abs(i-23.5f)/23.5f;
                wp.setColor(i%6==0?0xFFFF8A5C:0xFFFF3B2A);
                wp.setAlpha(120+(int)(135*Math.max(lv[i],center*0.35f)));
                bar.set(i*w+1,mid-bh/2,(i+1)*w-1,mid+bh/2); cv.drawRoundRect(bar,w/2,w/2,wp); }
            wp.setAlpha(255); } }
    /** 目标套件双侧 8 组遥测仪表台（01-08），全 passThrough 不吃触摸，按核心状态呼吸 */
    class TelemetryDeck extends View {
        final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        final ArrayList<String> logs=new ArrayList<>();
        final float[] measured=new float[1];
        long lastFrame=0;
        TelemetryDeck(){ super(MainActivity.this); passThrough(this); setElevation(dp(4));
            logs.add("CORE LINK ESTABLISHED"); logs.add("VIZOR OPTICAL OS 2.9.0"); }
        void log(String s){ if(s==null||s.trim().isEmpty())return;
            logs.add(0,s.trim().toUpperCase().replaceAll("\\s+"," "));
            while(logs.size()>8)logs.remove(logs.size()-1); invalidate(); }
        @Override protected void onDraw(Canvas cv){
            super.onDraw(cv);
            if(!deckOn||holo) return;
            int W=getWidth(),H=getHeight();
            float colW=Math.min(dp(96),W*0.225f), gap=dp(8);
            float top=dp(104), bot=H-dp(208);
            if(W<dp(360)||bot-top<dp(240))return;
            long t=System.currentTimeMillis();
            int a=(int)(255*("thinking".equals(coreStateName)||"speaking".equals(coreStateName)?0.92f:0.64f));
            drawColumn(cv,gap,top,colW,bot,a,0,t);
            drawColumn(cv,W-gap-colW,top,colW,bot,a,1,t);
            if(t-lastFrame>90){ lastFrame=t; h.postDelayed(this::invalidate,90); }
        }
        void drawColumn(Canvas cv,float x,float top,float w,float bot,int a,int side,long t){
            p.setStyle(Paint.Style.FILL); p.setAlpha(255);
            p.setColor(Color.argb((int)(a*0.34f),12,2,3)); cv.drawRect(x,top,x+w,bot,p);
            p.setStrokeWidth(Math.max(1,dp(1.5f))); p.setColor(Color.argb(a,255,59,42));
            cv.drawLine(side==0?x:x+w,top,side==0?x:x+w,bot,p);
            float phase=((t/7500f)+(side==1?0.5f:0f))%1f, sy=top+phase*(bot-top);
            p.setShader(new LinearGradient(0,sy-dp(28),0,sy,Color.TRANSPARENT,
                Color.argb((int)(a*0.24f),224,74,58),Shader.TileMode.CLAMP));
            cv.drawRect(x,sy-dp(28),x+w,sy,p); p.setShader(null);
            float ph=(bot-top)/4f;
            for(int i=0;i<4;i++){
                float py=top+i*ph;
                p.setTextSize(dp(7.5f)); p.setColor(Color.argb(a,255,106,77));
                cv.drawText(String.format(Locale.US,"%02d",side*4+i+1),x+dp(8),py+dp(14),p);
                p.setStrokeWidth(Math.max(1,dp(1.5f))); p.setColor(Color.argb(a,255,59,42));
                cv.drawLine(x+dp(8),py+dp(18),x+dp(36),py+dp(18),p);
                drawPanel(cv,side*4+i+1,x+dp(6),py+dp(22),w-dp(12),ph-dp(26),a,t);
                if(i>0){ p.setStrokeWidth(dp(0.5f)); p.setColor(Color.argb((int)(a*0.22f),255,110,80));
                    cv.drawLine(x+dp(6),py,x+w-dp(6),py,p); }
            }
        }
        void fitDraw(Canvas cv,String s,float x,float y,float w,Paint p){
            if(s==null||s.isEmpty()) return;
            float[] m=new float[1];
            int cut=p.breakText(s,true,w,m);
            cv.drawText(cut>=s.length()?s:s.substring(0,Math.max(1,cut-1)),x,y,p);
        }
        void drawPanel(Canvas cv,int idx,float x,float y,float w,float h,int a,long t){
            p.setTextSize(dp(7f)); p.setColor(Color.argb((int)(a*0.86f),255,179,166));
            if(idx==1){ /* 01 CORE MATRIX */
                float cell=Math.min(w/8f,h/8f), amp="thinking".equals(coreStateName)?1f:0.42f;
                for(int r=0;r<8;r++)for(int c=0;c<8;c++){
                    float v=(float)((Math.sin(t/420.0+r*0.9+c*1.3)+Math.cos(t/730.0+c*1.7-r*0.6))*0.25+0.5)*amp;
                    p.setColor(Color.argb((int)(a*(0.16f+0.8f*v)),255,59+((int)(v*60)),42));
                    cv.drawRect(x+c*cell+1,y+r*cell+1,x+(c+1)*cell-1,y+(r+1)*cell-1,p); }
            }else if(idx==2){ /* 02 NEURAL WAVEFORM */
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Math.max(1,dp(1.2f)));
                p.setColor(Color.argb(a,255,90,60)); float amp=Math.max(0.18f,lastSpeechLevel);
                cv.drawLine(x,y+h/2,x+w,y+h/2,p);
                for(int s=1;s<28;s++){
                    float x1=x+w*(s-1)/27f,x2=x+w*s/27f;
                    float v1=(float)(Math.sin(s*0.75+t/180.0)*Math.cos(s*0.21+t/540.0)*h*0.42f*amp);
                    float v2=(float)(Math.sin((s+1)*0.75+t/180.0)*Math.cos((s+1)*0.21+t/540.0)*h*0.42f*amp);
                    cv.drawLine(x1,y+h/2+v1,x2,y+h/2+v2,p); }
                p.setStyle(Paint.Style.FILL);
            }else if(idx==3){ /* 03 QUANTUM HELIX */
                for(int s=0;s<26;s++){
                    float ph=s*0.42f+t/620.0f, xx=x+w*(0.1f+0.8f*s/25f);
                    float a1=(float)Math.sin(ph)*h*0.38f,a2=(float)Math.sin(ph+Math.PI)*h*0.38f;
                    p.setColor(Color.argb((int)(a*0.9f),255,106,77));
                    cv.drawCircle(xx,y+h/2+a1,dp(1.6f),p);
                    p.setColor(Color.argb((int)(a*0.55f),255,210,122));
                    cv.drawCircle(xx,y+h/2+a2,dp(1.2f),p); }
            }else if(idx==4){ /* 04 SUBSYSTEM */
                int pct=batteryPct();
                String[] row={"CPU "+Runtime.getRuntime().availableProcessors()+"C",
                    "MEM "+(Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory())/1048576+"M",
                    pct>=0?"BATT "+pct+"%":"BATT --", cityEn()};
                for(int r=0;r<row.length;r++) fitDraw(cv,row[r],x,y+dp(9)+r*dp(11),w,p);
            }else if(idx==5){ /* 05 ATTITUDE */
                float cx=x+w/2,cy=y+h/2,r=Math.min(w,h)*0.36f;
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Math.max(1,dp(1.2f)));
                p.setColor(Color.argb((int)(a*0.55f),255,110,80)); cv.drawCircle(cx,cy,r,p);
                p.setColor(Color.argb(a,255,90,60));
                float ang=(float)(t/2400.0)%(float)(Math.PI*2);
                cv.drawLine(cx,cy,cx+(float)Math.cos(ang)*r,cy+(float)Math.sin(ang)*r,p);
                p.setStyle(Paint.Style.FILL); p.setColor(Color.argb(a,255,210,122));
                cv.drawCircle(cx,cy,dp(2),p);
            }else if(idx==6){ /* 06 ALLOCATION */
                int pct=batteryPct(); float mem=1f-(float)Runtime.getRuntime().freeMemory()/Math.max(1,Runtime.getRuntime().totalMemory());
                float[] vals={0.28f+0.35f*lastSpeechLevel,mem,pct>=0?pct/100f:0.5f};
                String[] lab={"CPU","MEM","PWR"};
                for(int r=0;r<3;r++){
                    float ry=y+dp(4)+r*dp(13);
                    p.setColor(Color.argb((int)(a*0.8f),255,179,166)); cv.drawText(lab[r],x,ry+dp(7),p);
                    cv.drawRect(x+dp(24),ry,x+w,ry+dp(5),p);
                    p.setColor(Color.argb(a,255,59,42));
                    cv.drawRect(x+dp(24),ry,x+dp(24)+(w-dp(24))*vals[r],ry+dp(5),p); }
            }else if(idx==7){ /* 07 UPLINK NODE */
                String[] row={"NODE "+(sp.getString("base","").contains("amd")?"AMD":"LINK"),
                    "RTT "+(lastApiMs>=0?lastApiMs+"ms":"--"),
                    "TOK "+sp.getLong("tokens",0), (sp.getBoolean("localMode",false)?"LOCAL":"ON")};
                for(int r=0;r<row.length;r++) fitDraw(cv,row[r],x,y+dp(9)+r*dp(11),w,p);
            }else{ /* 08 KERNEL LOG */
                for(int r=0;r<Math.min(6,logs.size());r++){
                    String s=logs.get(r);
                    p.setColor(Color.argb((int)(a*(r==0?1f:0.65f)),r==0?255:255,r==0?106:179,r==0?77:166));
                    int cut=p.breakText(s,true,w,measured);
                    String show=cut>=s.length()?s:s.substring(0,Math.max(1,cut-1));
                    cv.drawText(show,x,y+dp(8)+r*dp(10),p); }
            }
        }
    }
    /** 回复系绳 TETHER：核心锚点到聊天区顶部的三次贝塞尔 + 脉冲彗星（core-spec 4.6） */
    class VizorTetherView extends View {
        final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG); final Path path=new Path();
        float alpha=0;
        VizorTetherView(){ super(MainActivity.this); passThrough(this); setElevation(dp(3)); }
        @Override protected void onDraw(Canvas cv){
            super.onDraw(cv);
            boolean active=("thinking".equals(coreStateName)||"speaking".equals(coreStateName))&&deckOn&&!holo;
            long t=System.currentTimeMillis();
            alpha+=(active?1f:0f-alpha)*0.16f;
            if(alpha<0.02f)return;
            int W=getWidth(),H=getHeight();
            if(bottomPanel==null){ h.postDelayed(this::invalidate,60); return; }
            int[] loc=new int[2]; bottomPanel.getLocationOnScreen(loc);
            float sx=W*0.5f, sy=H*0.36f, ex=W*0.5f, ey=Math.max(sy+40,loc[1]-dp(8));
            float L=Math.abs(ey-sy), drift=(float)Math.sin(t/700.0)*7;
            float k1=Math.min(L*0.38f,160), k2=Math.min(L*0.30f,130);
            float c1x=sx+k1+drift, c1y=sy+k1*0.35f, c2x=ex-k2-drift, c2y=ey-k2*0.72f;
            path.reset(); path.moveTo(sx,sy);
            for(int i=1;i<=40;i++){ float u=i/40f, v=1-u;
                path.lineTo(v*v*v*sx+3*v*v*u*c1x+3*v*u*u*c2x+u*u*u*ex,
                            v*v*v*sy+3*v*v*u*c1y+3*v*u*u*c2y+u*u*u*ey); }
            p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND);
            int[][] layers={{7,255,40,30,10},{3,255,46,31,24},{1,255,120,80,90}};
            for(int[] l:layers){ p.setStrokeWidth(dp(l[0])*0.35f);
                p.setColor(Color.argb((int)(alpha*l[4]),l[1],l[2],l[3])); cv.drawPath(path,p); }
            float u=((t/1100f)%1f), v=1-u;
            float px=v*v*v*sx+3*v*v*u*c1x+3*v*u*u*c2x+u*u*u*ex;
            float py=v*v*v*sy+3*v*v*u*c1y+3*v*u*u*c2y+u*u*u*ey;
            p.setStyle(Paint.Style.FILL); p.setColor(Color.argb((int)(alpha*230),255,160,110));
            cv.drawCircle(px,py,dp(2.4f),p);
            cv.drawCircle(sx,sy,dp(1.8f),p); cv.drawCircle(ex,ey,dp(2f),p);
            p.setAlpha(255);
            h.postDelayed(this::invalidate,50);
        }
    }
    /** 径向轮盘：长按核心唤出六向快捷操作，单手可达 */
    class RadialWheelView extends View {
        final String[] labels={"语音","菜单","色阶","导航","娱乐","休眠"};
        final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        float cx,cy,r;
        RadialWheelView(){ super(MainActivity.this); setBackgroundColor(0xCC0A0101); setElevation(dp(30)); }
        void center(float x,float y){ cx=x; cy=y; }
        @Override protected void onDraw(Canvas cv){
            super.onDraw(cv);
            r=Math.min(Math.min(cx,getWidth()-cx),Math.min(cy,getHeight()-cy))*0.78f;
            r=Math.min(r,dp(132));
            float inner=r*0.34f;
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Math.max(1,dp(1.2f)));
            p.setColor(0x66FF3B2A); cv.drawCircle(cx,cy,r,p); cv.drawCircle(cx,cy,inner,p);
            p.setStyle(Paint.Style.FILL);
            for(int i=0;i<6;i++){
                double a0=Math.toRadians(i*60-90+4), a1=Math.toRadians((i+1)*60-90-4);
                p.setStyle(Paint.Style.FILL); p.setColor(0x33FF3B2A);
                cv.drawArc(cx-r,cy-r,cx+r,cy+r,(float)Math.toDegrees(a0),(float)Math.toDegrees(a1-a0),true,p);
                p.setColor(0xCCFF6A4D);
                double am=(a0+a1)/2;
                p.setTextSize(dp(11f)); p.setTextAlign(Paint.Align.CENTER);
                String s=labels[i];
                cv.drawText(s,(float)(cx+Math.cos(am)*(inner+r)/2),
                    (float)(cy+Math.sin(am)*(inner+r)/2)+dp(4),p);
            }
            p.setStyle(Paint.Style.FILL); p.setColor(0xEE0A0101); cv.drawCircle(cx,cy,inner,p);
            p.setStyle(Paint.Style.STROKE); p.setColor(0x66FF3B2A); cv.drawCircle(cx,cy,inner,p);
            p.setStyle(Paint.Style.FILL); p.setColor(0xFFFFEFE8); p.setTextSize(dp(10f)); p.setTextAlign(Paint.Align.CENTER);
            cv.drawText("景兆",cx,cy+dp(4),p);
        }
        @Override public boolean onTouchEvent(MotionEvent e){
            if(e.getAction()==MotionEvent.ACTION_UP){
                float dx=e.getX()-cx,dy=e.getY()-cy,d=(float)Math.hypot(dx,dy);
                int idx=(int)(((Math.toDegrees(Math.atan2(dy,dx))+360+30)%360)/60)%6;
                hideRadial();
                if(d>=r*0.34f&&d<=r*1.12f) runRadial(idx);
                return true;
            }
            return true;
        }
    }
    void showRadial(float x,float y){
        if(radialView==null||rootView==null) return;
        radialView.center(x,y); radialView.invalidate();
        rootView.addView(radialView,new FrameLayout.LayoutParams(-1,-1));
    }
    void hideRadial(){ if(radialView!=null){ ViewGroup gp=(ViewGroup)radialView.getParent();
        if(gp!=null) gp.removeView(radialView); } }
    void runRadial(int idx){
        switch(idx){
            case 0: interruptAll(); Voice.listen(this); break;
            case 1: menu(); break;
            case 2: gradeIdx=(gradeIdx+1)%3; sp.edit().putInt("gradeIdx",gradeIdx).apply(); applyGrade(true); break;
            case 3: openNavTransition(()->Nav.menu(this),false); break;
            case 4: Lane3.menu(this); break;
            case 5: toggleDormant(); break;
        }
    }
    int dp(int v){ return (int)(v*getResources().getDisplayMetrics().density+0.5f); }
    float dp(float v){ return v*getResources().getDisplayMetrics().density; }
    TextView tv(String s,int size,int col){ TextView v=new TextView(this); v.setText(s); v.setTextSize(size); v.setTextColor(col);
        v.setIncludeFontPadding(false); notoText(v,false,0.01f); return v; }
    TextView tv(String s,float size,int col){ TextView v=tv(s,(int)size,col); v.setTextSize(size); return v; }
    // 红色赛博粒子统一色板（HUD_CYAN 为历史名，实际是景兆红，勿改名：其他 lane 在用）
    static final int HUD_BG=0xFF170404,HUD_PANEL=0xFF200606,HUD_CYAN=0xFFFF3B2A,HUD_TEXT=0xFFFFEFE8,
        HUD_SUB=0xFFF0D8CE,HUD_DIM=0xFFFFB3A7,HUD_HINT=0xFFA97A6E,
        HUD_BRIGHT=0xFFFF6A4D,HUD_EMBER=0xFFFF8A5C,HUD_DEEP=0xFF8F1408;
    GradientDrawable grad(int c1,int c2,float radiusDp){ GradientDrawable g=new GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,new int[]{c1,c2}); g.setCornerRadius(dp((int)radiusDp)); return g; }
    // 按钮底：常态深红玻璃 / 按下亮红 / 聚焦描边 / 禁用变暗，primary 为实心红渐变
    StateListDrawable chipBg(boolean primary){ StateListDrawable st=new StateListDrawable();
        GradientDrawable pressed=grad(primary?0xFFFF5A36:0xB34A0D08,primary?0xFFE62E14:0xB32A0706,8);
        pressed.setStroke(Math.max(1,dp(1)),0xCCFF6A4D);
        GradientDrawable focused=grad(primary?0xFFFF4A2A:0x802A0706,primary?0xFFD9260E:0x801A0404,8);
        focused.setStroke(Math.max(1,dp(1)),0x99FF6A4D);
        GradientDrawable normal=grad(primary?0xFFF03A1E:0x662A0706,primary?0xFFC21E0A:0x66170404,8);
        normal.setStroke(Math.max(1,dp(1)),primary?0x88FF8A5C:0x40FF3B2A);
        GradientDrawable disabled=grad(0x402A0706,0x40170404,8);
        disabled.setStroke(Math.max(1,dp(1)),0x2AFF3B2A);
        st.addState(new int[]{android.R.attr.state_pressed},pressed);
        st.addState(new int[]{android.R.attr.state_focused},focused);
        st.addState(new int[]{-android.R.attr.state_enabled},disabled);
        st.addState(new int[]{},normal); return st; }
    // Lane5 省电/减动效判定: App 内省电开关、系统省电模式、系统动画时长=0 任一成立即降级动画
    boolean appPowerSave(){ return sp!=null&&sp.getBoolean("powerSave",false); }
    boolean systemPowerSave(){ try{ PowerManager pm=(PowerManager)getSystemService(POWER_SERVICE);
        return pm!=null&&pm.isPowerSaveMode(); }catch(Exception e){ return false; } }
    boolean reducedMotion(){ if(appPowerSave()||systemPowerSave()) return true;
        try{ return android.provider.Settings.Global.getFloat(getContentResolver(),
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,1f)==0f; }catch(Exception e){ return false; } }
    // 原生触感: 系统级 haptic(跟随系统触感开关), 不用网页式点击
    void haptic(View v,int type){ try{ if(sp==null||sp.getBoolean("haptics",true))
        v.performHapticFeedback(type,HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING); }catch(Exception ignored){} }
    // 按压物理: 按下微缩+触感, 松手弹簧过冲回弹(原生 App 手感); 滑出立即复位看得见已取消
    void pressFeedback(final View v){ v.setOnTouchListener((view,e)->{
        if(!view.isEnabled()) return false;
        switch(e.getActionMasked()){
            case MotionEvent.ACTION_DOWN:
                haptic(view,HapticFeedbackConstants.VIRTUAL_KEY);
                if(!reducedMotion()) view.animate().scaleX(0.94f).scaleY(0.94f).setDuration(80)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator()).start(); break;
            case MotionEvent.ACTION_MOVE:
                if((e.getX()<0||e.getY()<0||e.getX()>view.getWidth()||e.getY()>view.getHeight())
                        &&view.getScaleX()!=1f)
                    view.animate().scaleX(1f).scaleY(1f).setDuration(140)
                        .setInterpolator(new android.view.animation.OvershootInterpolator(2.2f)).start();
                break;
            case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL:
                view.animate().scaleX(1f).scaleY(1f).setDuration(reducedMotion()?0:240)
                    .setInterpolator(new android.view.animation.OvershootInterpolator(2.6f)).start(); break; }
        return false; }); }
    Button btn(String s){ Button b=new Button(this); b.setText(s);
        b.setTextColor(new android.content.res.ColorStateList(
            new int[][]{{android.R.attr.state_pressed},{-android.R.attr.state_enabled},{}},
            new int[]{0xFFFFEFE8,0xFF8A5A50,0xFFFFD9CC}));
        b.setTextSize(13); b.setAllCaps(false); notoText(b,false,0.10f); b.setMinWidth(0); b.setMinimumWidth(0);
        b.setMinHeight(dp(48)); b.setMinimumHeight(dp(48)); b.setIncludeFontPadding(false); // 48dp 单手可达下限
        b.setPadding(dp(14),dp(8),dp(14),dp(8)); b.setStateListAnimator(null);
        b.setBackground(chipBg(false)); pressFeedback(b); return b; }
    // 主按钮（发送等关键动作）：实心红渐变 + 暖白字
    Button btnPrimary(Button b){ b.setBackground(chipBg(true)); b.setTextColor(0xFFFFF6F0);
        notoText(b,true,0.14f); return b; }
    GradientDrawable hudBg(){ GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0xF2160404,0xF20A0101});
        g.setCornerRadius(dp(18)); g.setStroke(Math.max(1,dp(1)),0x66FF3B2A); return g; }
    // ===================== VIZOR 统一面板 UI（一级菜单 / 二级菜单 / 设置） =====================
    static class VItem {
        final String group, title, sub, badge;
        VItem(String group, String title, String sub, String badge){ this.group=group; this.title=title; this.sub=sub; this.badge=badge; }
    }
    interface VizorClick { void on(int idx); }

    GradientDrawable vizorPanelBg(){
        GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0xF7160405,0xF80A0101});
        g.setCornerRadius(dp(18)); g.setStroke(Math.max(1,dp(1)),0x66FF3B2A); return g;
    }
    GradientDrawable vizorCardBg(){
        GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0xCC1C0606,0xCC120303});
        g.setCornerRadius(dp(12)); g.setStroke(Math.max(1,dp(1)),0x33FF6A4D); return g;
    }
    GradientDrawable vizorBadgeBg(){
        GradientDrawable g=new GradientDrawable(); g.setColor(0x26FF3B2A); g.setCornerRadius(dp(10));
        g.setStroke(Math.max(1,dp(1)),0x66FF6A4D); return g;
    }
    StateListDrawable vizorRowBg(){
        StateListDrawable st=new StateListDrawable();
        GradientDrawable pressed=new GradientDrawable(); pressed.setColor(0x33FF3B2A); pressed.setCornerRadius(dp(10));
        st.addState(new int[]{android.R.attr.state_pressed},pressed);
        st.addState(new int[]{android.R.attr.state_focused},pressed);
        st.addState(new int[]{},new ColorDrawable(0)); return st;
    }
    View vizorDivider(int alpha){
        View v=new View(this);
        GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            new int[]{Color.argb(alpha,255,59,42),Color.argb(alpha/3,255,59,42),0x00FF3B2A});
        v.setBackground(g); return v;
    }
    View vizorHeader(String kicker, String title, View.OnClickListener onClose){
        LinearLayout hd=new LinearLayout(this); hd.setOrientation(LinearLayout.HORIZONTAL); hd.setGravity(Gravity.CENTER_VERTICAL);
        hd.setPadding(dp(16),dp(14),dp(12),dp(10));
        View bar=new View(this); GradientDrawable bbg=new GradientDrawable(); bbg.setColor(0xFFFF3B2A); bbg.setCornerRadius(dp(2));
        bar.setBackground(bbg); hd.addView(bar,new LinearLayout.LayoutParams(dp(3),dp(38)));
        LinearLayout titles=new LinearLayout(this); titles.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp=new LinearLayout.LayoutParams(0,-2,1); tlp.leftMargin=dp(12); hd.addView(titles,tlp);
        TextView k=tv("VIZOR // "+kicker,9,0xFFFF6A4D); hudLabel(k,0.26f); k.setIncludeFontPadding(false); titles.addView(k);
        TextView t=tv(title,22,HUD_TEXT); notoText(t,true,0.05f); t.setIncludeFontPadding(false);
        LinearLayout.LayoutParams tp=new LinearLayout.LayoutParams(-1,-2); tp.topMargin=dp(4); titles.addView(t,tp);
        if(onClose!=null){
            TextView x=tv("✕",15,HUD_DIM); x.setGravity(Gravity.CENTER);
            GradientDrawable xbg=new GradientDrawable(); xbg.setColor(0x1AFF3B2A); xbg.setCornerRadius(dp(10));
            xbg.setStroke(Math.max(1,dp(1)),0x44FF6A4D); x.setBackground(xbg);
            x.setContentDescription("关闭"); x.setOnClickListener(onClose); pressFeedback(x);
            hd.addView(x,new LinearLayout.LayoutParams(dp(40),dp(40)));
        }
        return hd;
    }
    /** 统一 VIZOR 玻璃面板弹窗：header + 可滚动内容 + 可选 footer；autoHeight=false 时占屏高 92% */
    Dialog showVizorSheet(String kicker, String title, View content, View footer, boolean autoHeight){
        final Dialog[] holder=new Dialog[1];
        boolean land=getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE;
        int padH=dp(land?16:10), padV=dp(land?8:26), padVb=dp(land?8:22);
        FrameLayout root=new FrameLayout(this);
        root.setPadding(padH,padV,padH,padVb);
        root.setBackgroundColor(0);
        LinearLayout panel=new LinearLayout(this); panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(vizorPanelBg()); panel.setElevation(dp(14)); panel.setClickable(true);
        View.OnClickListener close=v->{ if(holder[0]!=null) holder[0].dismiss(); };
        panel.addView(vizorHeader(kicker,title,close),new LinearLayout.LayoutParams(-1,-2));
        panel.addView(vizorDivider(0xBB),new LinearLayout.LayoutParams(-1,Math.max(1,dp(1))));
        ScrollView sv=new ScrollView(this); sv.setFillViewport(false); sv.setVerticalFadingEdgeEnabled(true);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER); sv.setVerticalScrollBarEnabled(false); sv.setHorizontalScrollBarEnabled(false);
        sv.setBackgroundColor(0);
        if(content!=null) sv.addView(content,new FrameLayout.LayoutParams(-1,-2));
        panel.addView(sv,new LinearLayout.LayoutParams(-1,0,1f));
        if(footer!=null) panel.addView(footer,new LinearLayout.LayoutParams(-1,-2));
        int screenW=getResources().getDisplayMetrics().widthPixels, screenH=getResources().getDisplayMetrics().heightPixels;
        int availH=Math.max(dp(land?150:240),screenH-padV-padVb);
        int panelW=land?Math.min(screenW-padH*2,dp(640)):-1;
        int panelH;
        if(autoHeight){
            int cw=Math.max(dp(200),(land&&panelW>0)?panelW:screenW-dp(20));
            int ch=0, fh=0;
            if(content!=null){
                content.measure(View.MeasureSpec.makeMeasureSpec(cw,View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
                ch=content.getMeasuredHeight();
            }
            if(footer!=null){
                footer.measure(View.MeasureSpec.makeMeasureSpec(cw,View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
                fh=footer.getMeasuredHeight();
            }
            panelH=Math.min((int)(availH*0.94),dp(72)+ch+fh+dp(8));
            panelH=Math.max(panelH,dp(160));
        }else panelH=(int)(availH*0.96);
        root.addView(panel,new FrameLayout.LayoutParams(panelW,panelH,Gravity.CENTER));
        Dialog d=new Dialog(this,android.R.style.Theme_Material_NoActionBar);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setContentView(root);
        d.setCanceledOnTouchOutside(true);
        d.show();
        Window w=d.getWindow();
        if(w!=null){
            w.setBackgroundDrawable(new ColorDrawable(0));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(lightMode==0?0.78f:0.9f);
            try{ w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE); }catch(Exception ignored){}
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT,WindowManager.LayoutParams.MATCH_PARENT);
        }
        holder[0]=d;
        root.setOnClickListener(v->d.dismiss());
        if(!reducedMotion()){
            root.setAlpha(0f); panel.setTranslationY(dp(18)); panel.setScaleX(0.97f); panel.setScaleY(0.97f);
            root.animate().alpha(1f).setDuration(180).start();
            panel.animate().translationY(0f).scaleX(1f).scaleY(1f).setDuration(260)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(1.4f)).start();
        }
        return d;
    }
    /** 统一分组菜单（一级/二级）：编号 + 标题 + 说明 + 状态徽标 + ›，分组标题与 stagger 入场 */
    void showVizorMenu(String kicker, String title, final VItem[] items, final VizorClick cb){
        final Dialog[] menuDlg=new Dialog[1];
        LinearLayout list=new LinearLayout(this); list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(10),dp(4),dp(10),dp(10));
        ArrayList<View> rows=new ArrayList<>();
        String lastGroup=null;
        for(int i=0;i<items.length;i++){
            final int idx=i; final VItem it=items[i];
            if(it.group!=null&&!it.group.equals(lastGroup)){
                lastGroup=it.group;
                LinearLayout gh=new LinearLayout(this); gh.setOrientation(LinearLayout.HORIZONTAL); gh.setGravity(Gravity.CENTER_VERTICAL);
                gh.setPadding(dp(8),dp(12),dp(8),dp(4));
                TextView g=tv(it.group,9,0xFFFF6A4D); hudLabel(g,0.24f); g.setIncludeFontPadding(false); gh.addView(g);
                View gl=new View(this);
                gl.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                    new int[]{0x55FF3B2A,0x00FF3B2A}));
                LinearLayout.LayoutParams glp=new LinearLayout.LayoutParams(0,Math.max(1,dp(1)),1);
                glp.leftMargin=dp(10); gh.addView(gl,glp);
                list.addView(gh,new LinearLayout.LayoutParams(-1,-2));
            }
            LinearLayout row=new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(58)); row.setPadding(dp(8),dp(9),dp(8),dp(9));
            row.setBackground(vizorRowBg()); row.setClickable(true);
            TextView num=tv(String.format(Locale.US,"%02d",i+1),10,0x88FF6A4D); hudLabel(num,0.06f);
            num.setIncludeFontPadding(false); row.addView(num,new LinearLayout.LayoutParams(dp(26),-2));
            View vl=new View(this); vl.setBackgroundColor(0x33FF6A4D);
            LinearLayout.LayoutParams vlp=new LinearLayout.LayoutParams(Math.max(1,dp(1)),dp(26));
            vlp.leftMargin=dp(2); vlp.rightMargin=dp(10); row.addView(vl,vlp);
            LinearLayout mid=new LinearLayout(this); mid.setOrientation(LinearLayout.VERTICAL);
            row.addView(mid,new LinearLayout.LayoutParams(0,-2,1));
            TextView t=tv(it.title,15.5f,HUD_TEXT); notoText(t,false,0.02f); t.setIncludeFontPadding(false); mid.addView(t);
            if(it.sub!=null&&!it.sub.isEmpty()){
                TextView s=tv(it.sub,11,HUD_HINT); notoText(s,false,0.01f); s.setIncludeFontPadding(false);
                LinearLayout.LayoutParams sp=new LinearLayout.LayoutParams(-1,-2); sp.topMargin=dp(3); mid.addView(s,sp);
            }
            if(it.badge!=null&&!it.badge.isEmpty()){
                TextView bd=tv(it.badge,10,HUD_BRIGHT); notoText(bd,true,0.05f); bd.setIncludeFontPadding(false);
                bd.setPadding(dp(9),dp(4),dp(9),dp(4)); bd.setBackground(vizorBadgeBg());
                LinearLayout.LayoutParams blp=new LinearLayout.LayoutParams(-2,-2); blp.leftMargin=dp(6); row.addView(bd,blp);
            }
            TextView chev=tv("›",18,0x99FF6A4D); notoText(chev,false,0); chev.setIncludeFontPadding(false);
            LinearLayout.LayoutParams clp=new LinearLayout.LayoutParams(-2,-2); clp.leftMargin=dp(6); row.addView(chev,clp);
            row.setOnClickListener(v->{ if(menuDlg[0]!=null) menuDlg[0].dismiss(); if(cb!=null) cb.on(idx); });
            list.addView(row,new LinearLayout.LayoutParams(-1,-2));
            rows.add(row);
            if(i<items.length-1){
                View dv=new View(this); dv.setBackgroundColor(0x1AFF3B2A);
                LinearLayout.LayoutParams dlp=new LinearLayout.LayoutParams(-1,Math.max(1,dp(1))); dlp.leftMargin=dp(44); dlp.rightMargin=dp(8);
                list.addView(dv,dlp);
            }
        }
        menuDlg[0]=showVizorSheet(kicker,title,list,null,true);
        if(!reducedMotion()){
            for(int i=0;i<rows.size();i++){
                View r=rows.get(i); r.setAlpha(0f); r.setTranslationY(dp(12));
                r.animate().alpha(1f).translationY(0f).setStartDelay(Math.min(i,14)*24L).setDuration(220).start();
            }
        }
    }
    AlertDialog.Builder hud(String title){ return new AlertDialog.Builder(this,android.R.style.Theme_Material_Dialog_NoActionBar).setTitle(title); }
    AlertDialog hudShow(AlertDialog.Builder b){ return hudShow(b,0.92f,-2); }
    AlertDialog hudShow(AlertDialog.Builder b,float wr,float hr){ return hudShow(b,wr,hr<0?-2:(int)(getResources().getDisplayMetrics().heightPixels*hr)); }
    AlertDialog hudShow(AlertDialog.Builder b,float wr,int height){ AlertDialog d=b.create(); d.show(); Window w=d.getWindow();
        if(w!=null){ w.setBackgroundDrawable(hudBg()); w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND); w.setDimAmount(lightMode==0?0.74f:0.88f);
            w.setWindowAnimations(android.R.style.Animation_Dialog);
            int ww=(int)(getResources().getDisplayMetrics().widthPixels*wr);
            if(getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE) ww=Math.min(ww,dp(620));
            w.setLayout(ww,height); }
        TextView title=(TextView)d.findViewById(android.R.id.title);
        if(title!=null){ title.setTextColor(HUD_TEXT); title.setTextSize(17);
            notoText(title,true,0.08f);
            title.setIncludeFontPadding(false); }
        TextView msg=(TextView)d.findViewById(android.R.id.message);
        if(msg!=null){ msg.setTextColor(lightMode==1?HUD_TEXT:HUD_SUB); msg.setTextSize(15); msg.setLineSpacing(dp(3),1.28f);
            msg.setTextIsSelectable(true); }
        int[] which={AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_NEUTRAL};
        for(int i=0;i<which.length;i++){ Button bt=d.getButton(which[i]); if(bt==null) continue;
            bt.setAllCaps(false); bt.setTextSize(15); bt.setIncludeFontPadding(false);
            bt.setMinHeight(dp(48)); bt.setMinimumHeight(dp(48));
            bt.setPadding(dp(16),dp(8),dp(16),dp(8)); bt.setStateListAnimator(null);
            bt.setTextColor(i==0?0xFFFFF6F0:HUD_DIM);
            notoText(bt,i==0,0.10f);
            bt.setBackground(chipBg(i==0)); pressFeedback(bt); }
        try{ ListView lv=d.getListView(); if(lv!=null){ lv.setDivider(new ColorDrawable(0x22FF3B2A)); lv.setDividerHeight(1);
            lv.setCacheColorHint(0); lv.setSelector(hudItemBg()); lv.setVerticalFadingEdgeEnabled(true);
            lv.setOverScrollMode(View.OVER_SCROLL_NEVER); lv.setVerticalScrollBarEnabled(false); } }catch(Exception e){}
        return d; }
    StateListDrawable hudItemBg(){ StateListDrawable st=new StateListDrawable();
        GradientDrawable pressed=grad(0x40FF3B2A,0x1AFF3B2A,10);
        st.addState(new int[]{android.R.attr.state_pressed},pressed);
        st.addState(new int[]{android.R.attr.state_focused},pressed);
        st.addState(new int[]{},new ColorDrawable(0)); return st; }
    ArrayAdapter<String> hudAdapter(final String[] items){ return new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,items){
        public View getView(int pos,View cv,ViewGroup parent){
            LinearLayout row=new LinearLayout(MainActivity.this); row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(56)); row.setPadding(dp(18),dp(11),dp(16),dp(11)); row.setBackground(hudItemBg());
            TextView num=tv(String.format(Locale.US,"%02d",pos+1),10,0x88FF6A4D); hudLabel(num,0.06f); num.setIncludeFontPadding(false);
            row.addView(num,new LinearLayout.LayoutParams(dp(26),-2));
            View vl=new View(MainActivity.this); vl.setBackgroundColor(0x33FF6A4D);
            LinearLayout.LayoutParams vlp=new LinearLayout.LayoutParams(Math.max(1,dp(1)),dp(24));
            vlp.leftMargin=dp(2); vlp.rightMargin=dp(10); row.addView(vl,vlp);
            TextView t=tv(items[pos],15.5f,HUD_SUB); notoText(t,false,0.03f); t.setIncludeFontPadding(false);
            row.addView(t,new LinearLayout.LayoutParams(0,-2,1));
            TextView chev=tv("›",17,0x88FF6A4D); notoText(chev,false,0); chev.setIncludeFontPadding(false);
            row.addView(chev,new LinearLayout.LayoutParams(-2,-2));
            return row; } }; }
    // 输入框底：聚焦时描边变亮、底色微抬
    StateListDrawable hudEditBg(){ StateListDrawable st=new StateListDrawable();
        GradientDrawable focused=grad(0xFF2E0806,0xFF200606,8);
        focused.setStroke(Math.max(1,dp(1)),0xCCFF6A4D);
        GradientDrawable normal=grad(0xFF1E0505,0xFF160404,8);
        normal.setStroke(Math.max(1,dp(1)),0x44FF3B2A);
        st.addState(new int[]{android.R.attr.state_focused},focused);
        st.addState(new int[]{},normal); return st; }
    EditText hudEdit(String hint){ EditText e=new EditText(this); e.setHint(hint); e.setTextColor(HUD_TEXT);
        e.setHintTextColor(HUD_HINT); e.setSingleLine(true); e.setTextSize(15); e.setIncludeFontPadding(false); notoText(e,false,0.02f);
        e.setMinHeight(dp(48)); e.setBackground(hudEditBg());
        if(Build.VERSION.SDK_INT>=29) e.setTextCursorDrawable(new ColorDrawable(HUD_BRIGHT));
        e.setPadding(dp(14),dp(11),dp(14),dp(11)); return e; }
    FrameLayout hudWrap(View v){ FrameLayout f=new FrameLayout(this); f.setPadding(dp(20),dp(10),dp(20),dp(6)); f.addView(v); return f; }
    ScrollView hudBody(String text){ TextView t=tv(text,15,HUD_SUB); t.setLineSpacing(dp(3),1.3f);
        t.setPadding(dp(20),dp(10),dp(20),dp(16)); t.setTextIsSelectable(true);
        ScrollView sv=new ScrollView(this); sv.setBackgroundColor(0); sv.addView(t);
        sv.setVerticalFadingEdgeEnabled(true); sv.setOverScrollMode(View.OVER_SCROLL_NEVER); sv.setVerticalScrollBarEnabled(false); sv.setHorizontalScrollBarEnabled(false); return sv; }
    TextView hudHead(String s){ TextView t=tv("▍"+s,12,HUD_EMBER);
        notoText(t,true,0.16f);
        t.setPadding(0,dp(18),0,dp(6)); return t; }
    TextView loadingView; boolean thinkingUi=false; int thinkStep=0;
    protected void onCreate(Bundle b){ super.onCreate(b); sp=getSharedPreferences("hermes",MODE_PRIVATE); translateMode=sp.getBoolean("translateMode",false);
        if(sp.getLong("first",0)==0) sp.edit().putLong("first",System.currentTimeMillis()).apply();
        if(!sp.getBoolean("v14fix",false)) sp.edit().putBoolean("localMode",false).putBoolean("v14fix",true).apply();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        tts=new TextToSpeech(this,this);
        FrameLayout root=new FrameLayout(this); rootView=root;
        GradientDrawable vignette=new GradientDrawable(); vignette.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        vignette.setGradientCenter(0.5f,0.36f);
        vignette.setGradientRadius(Math.max(getResources().getDisplayMetrics().widthPixels,
            getResources().getDisplayMetrics().heightPixels)*0.85f);
        vignette.setColors(new int[]{0xFF2E0705,0xFF170404,0xFF0A0101});
        root.setBackground(vignette);
        core=new WebView(this); core.setBackgroundColor(0xFF0A0101); core.setAlpha(0f);
        core.setOverScrollMode(View.OVER_SCROLL_NEVER);
        core.setVerticalScrollBarEnabled(false); core.setHorizontalScrollBarEnabled(false);
        core.setLayerType(View.LAYER_TYPE_HARDWARE,null);
        core.getSettings().setJavaScriptEnabled(true); core.getSettings().setDomStorageEnabled(true);
        core.getSettings().setBuiltInZoomControls(false); core.getSettings().setDisplayZoomControls(false);
        core.getSettings().setSupportZoom(false); core.getSettings().setTextZoom(100);
        core.setWebViewClient(new WebViewClient(){ public void onPageFinished(WebView v,String u){
            coreReady=true; core.animate().alpha(1f).setDuration(reducedMotion()?0:600).start();
            corePost("{type:'vizor-silk',hud:false,micro:false}"); // 原生 HUD 接管：隐藏核心内微排印与悬停 HUD，避免文字重叠
            applyGrade(false); applyLayout(); applyLightMode(lightMode);
            if(appPowerSave()){ core.evaluateJavascript("setPaused(true)",null); // 省电: 启动即暂停核心动画,不跑700粒子开机动画
                h.postDelayed(()->speak(greetText()),600); } else bootAnim();
            if(loadingView!=null){ final View lv=loadingView; loadingView=null;
                lv.animate().alpha(0f).setDuration(500).withEndAction(()->{
                    ViewGroup p=(ViewGroup)lv.getParent(); if(p!=null) p.removeView(lv); }).start(); } }});
        core.loadUrl("file:///android_asset/core.html?embed");
        root.addView(core,new FrameLayout.LayoutParams(-1,-1));
        // 核心加载态：粒子核心就绪前不留黑屏，呼吸式提示
        loadingView=tv("AWAITING_\n景兆 HERMES · CORE BOOT",15,HUD_DIM);
        loadingView.setGravity(Gravity.CENTER); loadingView.setLineSpacing(dp(10),1.35f);
        loadingView.setPadding(dp(28),0,dp(28),0); loadingView.setEllipsize(null);
        hudLabel(loadingView,0.24f); passThrough(loadingView); // 加载层不挡核心拖动
        root.addView(loadingView,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        android.animation.ObjectAnimator pulse=android.animation.ObjectAnimator.ofFloat(loadingView,"alpha",0.35f,1f);
        pulse.setDuration(900); pulse.setRepeatMode(android.animation.ValueAnimator.REVERSE);
        pulse.setRepeatCount(android.animation.ValueAnimator.INFINITE); pulse.start();
        h.postDelayed(()->{ if(loadingView!=null)
            loadingView.setText("AWAITING_\n景兆 HERMES · CORE SLOW, SIR"); },12000);
        setupCoreTouch();
        // Lane3 顶部 HUD(博主同款): 左上 AWAITING_ 大字 + 细线 + TELEMETRY 行, 右上 V 标志细框
        // 全部 passThrough: 只看不摸, 触摸直达下层核心 WebView, 拖动/缩放不受影响
        hudTop=new LinearLayout(this); hudTop.setOrientation(LinearLayout.VERTICAL);
        awaitingView=tv("AWAITING_",26,0xFFFFEFE8); hudLabel(awaitingView,0.20f); passThrough(awaitingView);
        awaitingView.setSingleLine(true); awaitingView.setEllipsize(null);
        awaitingView.setHorizontallyScrolling(false); awaitingView.setPadding(0,0,dp(4),0);
        awaitingView.setIncludeFontPadding(true); // 下划线/字脚不被裁
        hudTop.addView(awaitingView);
        hudLine=new View(this); hudLine.setBackgroundColor(0x66FF3B2A); passThrough(hudLine);
        LinearLayout.LayoutParams hlp=new LinearLayout.LayoutParams(dp(148),Math.max(1,dp(1)));
        hlp.topMargin=dp(7); hlp.bottomMargin=dp(7); hudTop.addView(hudLine,hlp);
        telemetryView=tv("",10,HUD_DIM); hudLabel(telemetryView,0.16f);
        telemetryView.setLineSpacing(dp(3),1.35f); passThrough(telemetryView);
        hudTop.addView(telemetryView); passThrough(hudTop); hudTop.setElevation(dp(5));
        fitStatusLabel(); // 按最长状态词定宽, THINKING_/SPEAKING_/LISTENING_ 切换不再被裁
        FrameLayout.LayoutParams htp=new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.LEFT);
        htp.topMargin=dp(18); htp.leftMargin=dp(18); root.addView(hudTop,htp);
        vMarkView=tv("V",17,0xFFFFEFE8); hudLabel(vMarkView,0f); vMarkView.setGravity(Gravity.CENTER);
        GradientDrawable vm=new GradientDrawable(); vm.setColor(0x1AFF3B2A); vm.setCornerRadius(dp(3));
        vm.setStroke(Math.max(1,dp(1)),0x66FF3B2A); vMarkView.setBackground(vm);
        passThrough(vMarkView); vMarkView.setElevation(dp(5));
        FrameLayout.LayoutParams vmp=new FrameLayout.LayoutParams(dp(36),dp(36),Gravity.TOP|Gravity.RIGHT);
        vmp.topMargin=dp(18); vmp.rightMargin=dp(18); root.addView(vMarkView,vmp);
        // 菜单键从右上角(单手够不着)挪到右下拇指区、底栏上方; 横屏在 applyLayout 里挪左下
        menuBtn=btn("\u2630"); menuBtn.setTextSize(20); menuBtn.setElevation(dp(12));
        menuBtn.setPadding(0,0,0,0); menuBtn.setContentDescription("菜单");
        menuBtn.setOnClickListener(v->menu());
        FrameLayout.LayoutParams mp=new FrameLayout.LayoutParams(dp(56),dp(56),Gravity.BOTTOM|Gravity.RIGHT);
        mp.bottomMargin=dp(264); mp.rightMargin=dp(14); root.addView(menuBtn,mp); topBar=new LinearLayout(this);
        holoStatus=tv("",13,HUD_DIM); hudLabel(holoStatus,0.10f); passThrough(holoStatus); holoStatus.setPadding(dp(16),dp(12),dp(16),dp(12));
        holoStatus.setLineSpacing(dp(3),1.3f); holoStatus.setElevation(dp(6));
        GradientDrawable hb=grad(0xCC2A0706,0xCC170404,16); hb.setStroke(Math.max(1,dp(1)),0x55FF3B2A);
        holoStatus.setBackground(hb); holoStatus.setVisibility(View.GONE);
        FrameLayout.LayoutParams hp=new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.LEFT);
        hp.topMargin=dp(14); hp.leftMargin=dp(14); root.addView(holoStatus,hp);
        holoExit=btn("退出全息 \u2715"); holoExit.setVisibility(View.GONE); holoExit.setElevation(dp(6));
        holoExit.setOnClickListener(v->{ if(holo) toggleHolo(); });
        FrameLayout.LayoutParams ep=new FrameLayout.LayoutParams(-2,dp(52),Gravity.BOTTOM|Gravity.RIGHT);
        ep.bottomMargin=dp(14); ep.rightMargin=dp(14); root.addView(holoExit,ep); // 右下拇指区,单手可退
        // 全息模式底部快捷条：语音/输入/菜单（全息不再只能看）
        holoBar=new LinearLayout(this); holoBar.setOrientation(LinearLayout.HORIZONTAL);
        holoBar.setGravity(Gravity.CENTER_VERTICAL); holoBar.setVisibility(View.GONE);
        holoBar.setElevation(dp(8)); holoBar.setPadding(dp(4),dp(4),dp(4),dp(4));
        GradientDrawable hbb=grad(0xCC2A0706,0xCC170404,24); hbb.setStroke(Math.max(1,dp(1)),0x66FF3B2A);
        holoBar.setBackground(hbb);
        holoMicBtn=btn("\uD83C\uDFA4 语音");
        holoMicBtn.setOnClickListener(v->{ long nowMs=System.currentTimeMillis();
            if(nowMs-lastMicAt<700) return; lastMicAt=nowMs; interruptAll(); Voice.listen(this); });
        Button holoIn=btn("\u2328 输入"); holoIn.setOnClickListener(v->holoInput());
        Button holoMenu=btn("\u2630 菜单"); holoMenu.setOnClickListener(v->menu());
        LinearLayout.LayoutParams hblp1=new LinearLayout.LayoutParams(-2,-2); hblp1.rightMargin=dp(6);
        holoBar.addView(holoMicBtn,hblp1);
        holoBar.addView(holoIn,new LinearLayout.LayoutParams(-2,-2));
        LinearLayout.LayoutParams hblp2=new LinearLayout.LayoutParams(-2,-2); hblp2.leftMargin=dp(6);
        holoBar.addView(holoMenu,hblp2);
        FrameLayout.LayoutParams hbp=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        hbp.bottomMargin=dp(10); root.addView(holoBar,hbp);
        LinearLayout bottom=new LinearLayout(this); bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setPadding(dp(16),dp(5),dp(16),dp(8)); bottom.setElevation(dp(10));
        bottom.setBackground(bottomBg(false));
        status=tv("",11,HUD_DIM); status.setTextSize(10f); status.setGravity(Gravity.CENTER);
        status.setLines(1); status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        status.setLineSpacing(dp(2),1.35f); hudLabel(status,0.14f);
        status.setPadding(0,0,0,dp(2)); status.setMinHeight(dp(22)); // 单行高, 不再挤压核心
        bottom.addView(status);
        // 底部字幕式回复(博主同款红色字幕「景兆：…」): 只呈现最新一句, 全文在下方记录里
        subtitleView=tv("",16,0xFFFF4A2A); notoText(subtitleView,true,0.03f);
        subtitleView.setGravity(Gravity.CENTER); subtitleView.setLines(2); // 固定两行: 空/一句/两句同高, 底栏不跳
        subtitleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        subtitleView.setLineSpacing(dp(2),1.3f);
        subtitleView.setShadowLayer(dp(6),0,0,0xAAFF3B2A);
        subtitleView.setPadding(dp(6),dp(1),dp(6),dp(3)); subtitleView.setMinHeight(dp(44));
        passThrough(subtitleView);
        bottom.addView(subtitleView);
        scroll=new ScrollView(this); chat=tv("",15,HUD_SUB); chat.setLineSpacing(dp(3),1.32f);
        chat.setTextIsSelectable(true); chat.setPadding(dp(2),dp(2),dp(2),dp(2));
        /* 划词探针：选中回复文字后直接解释 / 翻译 / 追问 / 朗读 */
        chat.setCustomSelectionActionModeCallback(new ActionMode.Callback(){
            public boolean onCreateActionMode(ActionMode m,Menu mn){
                mn.add(0,901,0,"景兆探针 · 解释"); mn.add(0,902,0,"景兆探针 · 翻译");
                mn.add(0,903,0,"景兆探针 · 追问"); mn.add(0,904,0,"景兆探针 · 朗读"); return true; }
            public boolean onPrepareActionMode(ActionMode m,Menu mn){ return false; }
            public boolean onActionItemClicked(ActionMode m,MenuItem it){
                int s=chat.getSelectionStart(),e=chat.getSelectionEnd();
                if(s>=0&&e>s){ String sel=chat.getText().subSequence(s,e).toString().trim();
                    if(!sel.isEmpty()){ int id=it.getItemId();
                        if(id==901) ask("解释："+sel);
                        else if(id==902) ask("翻译："+sel);
                        else if(id==903) ask("关于「"+sel+"」，请展开说说");
                        else speak(sel); } }
                m.finish(); return true; }
            public void onDestroyActionMode(ActionMode m){}
        });
        chat.setText("",TextView.BufferType.EDITABLE); chat.setGravity(Gravity.TOP);
        scroll.setFillViewport(true); // 输出框固定高(dp66/横屏dp46)内部滚动, 内容增减不改变框高
        scroll.setVerticalFadingEdgeEnabled(true); scroll.setOverScrollMode(View.OVER_SCROLL_NEVER); scroll.setVerticalScrollBarEnabled(false); scroll.setHorizontalScrollBarEnabled(false);
        notoText(chat,false,0.02f); scroll.addView(chat); bottom.addView(scroll,new LinearLayout.LayoutParams(-1,dp(54)));
        wave=new WaveView(this); wave.setVisibility(View.INVISIBLE); bottom.addView(wave,new LinearLayout.LayoutParams(-1,dp(22)));
        View divider=new View(this); divider.setBackgroundColor(0x33FF3B2A);
        LinearLayout.LayoutParams dvp=new LinearLayout.LayoutParams(-1,Math.max(1,dp(1)));
        dvp.topMargin=dp(4); dvp.bottomMargin=dp(6); bottom.addView(divider,dvp);
        LinearLayout row=new LinearLayout(this); row.setGravity(Gravity.CENTER_VERTICAL);
        micBtn=btn("\uD83C\uDFA4 语音"); micBtn.setContentDescription("语音");
        micBtn.setOnClickListener(v->{ long nowMs=System.currentTimeMillis();
            if(nowMs-lastMicAt<700) return; lastMicAt=nowMs; // 连点防误触: 不重复打断+重听
            interruptAll(); Voice.listen(this); });
        LinearLayout.LayoutParams micLp=new LinearLayout.LayoutParams(-2,-2); micLp.rightMargin=dp(10);
        row.addView(micBtn,micLp);
        input=new EditText(this); input.setHint("对景兆说话…"); input.setTextColor(HUD_TEXT);
        input.setHintTextColor(HUD_HINT); input.setSingleLine(true); input.setTextSize(15); notoText(input,false,0.02f);
        input.setIncludeFontPadding(false); input.setMinHeight(dp(48));
        input.setBackground(hudEditBg());
        if(Build.VERSION.SDK_INT>=29) input.setTextCursorDrawable(new ColorDrawable(HUD_BRIGHT));
        input.setPadding(dp(16),dp(11),dp(16),dp(11));
        row.addView(input,new LinearLayout.LayoutParams(0,-2,1));
        Button stop=btn("停"); stopBtn=stop; stop.setContentDescription("停止播报");
        stop.setOnClickListener(v->interruptAll());
        LinearLayout.LayoutParams stopLp=new LinearLayout.LayoutParams(-2,-2); stopLp.leftMargin=dp(10);
        row.addView(stop,stopLp);
        Button send=btnPrimary(btn("发送")); sendBtn=send; send.setContentDescription("发送");
        send.setOnClickListener(v->{String str=input.getText().toString().trim();
            if(!str.isEmpty()){input.setText(""); interruptAll(); ask(str);}});
        // 停/发送相邻最易误触: 间距拉到14dp, 发送在最右拇指位且为实心主按钮
        LinearLayout.LayoutParams sendLp=new LinearLayout.LayoutParams(-2,-2); sendLp.leftMargin=dp(14);
        row.addView(send,sendLp);
        bottom.addView(row); bottomPanel=bottom; rowBar=bottom;
        FrameLayout.LayoutParams bp=new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM);
        bp.leftMargin=dp(10); bp.rightMargin=dp(10); bp.bottomMargin=dp(10);
        root.addView(bottom,bp);
        if(!reducedMotion()){ bottom.setTranslationY(dp(36)); bottom.setAlpha(0f);
            bottom.animate().translationY(0f).alpha(1f).setStartDelay(120).setDuration(420)
                .setInterpolator(new android.view.animation.OvershootInterpolator(1.4f)).start();
            menuBtn.setScaleX(0f); menuBtn.setScaleY(0f);
            menuBtn.animate().scaleX(1f).scaleY(1f).setStartDelay(320).setDuration(360)
                .setInterpolator(new android.view.animation.OvershootInterpolator(2.4f)).start(); }
        telemetryDeck=new TelemetryDeck();
        root.addView(telemetryDeck,new FrameLayout.LayoutParams(-1,-1));
        tetherView=new VizorTetherView();
        root.addView(tetherView,new FrameLayout.LayoutParams(-1,-1));
        radialView=new RadialWheelView();
        islandView=tv("◌ TASK · IDLE",9,0xFFFFB3A7); hudLabel(islandView,0.18f);
        islandView.setGravity(Gravity.CENTER);
        GradientDrawable ib=new GradientDrawable(); ib.setColor(0xCC170404); ib.setCornerRadius(dp(16));
        ib.setStroke(Math.max(1,dp(1)),0x77FF3B2A); islandView.setBackground(ib);
        islandView.setPadding(dp(14),dp(7),dp(14),dp(7));
        islandView.setOnClickListener(v->showIslandTimeline());
        islandView.setVisibility(View.GONE);
        FrameLayout.LayoutParams ip=new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.RIGHT);
        ip.topMargin=dp(64); ip.rightMargin=dp(18); root.addView(islandView,ip);
        // 暗光压暗层: 不拦截触摸, 只把整屏光感压下来(夜间不刺眼); 强光时 alpha=0
        dimOverlay=new View(this); dimOverlay.setBackgroundColor(0xFF000000); dimOverlay.setAlpha(0f);
        passThrough(dimOverlay); dimOverlay.setElevation(dp(20)); // 只压暗视觉, 触摸穿透到核心/底栏
        root.addView(dimOverlay,new FrameLayout.LayoutParams(-1,-1));
        setContentView(root); tick(); greet(); proactiveTick(); Agent.start(this);
        h.postDelayed(navWatch,600); // 导航返回侦测(见 pollNavReturn)
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission("android.permission.POST_NOTIFICATIONS")!=0)
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"},2);
        if(!sp.getBoolean("onboarded",false)) onboard();
    }
    void applyLayout(){ boolean land=getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE;
        fitStatusLabel(); // 横竖屏/字体缩放后按新屏宽重算状态大字, 不截断
        if(bottomPanel!=null){ FrameLayout.LayoutParams bp=(FrameLayout.LayoutParams)bottomPanel.getLayoutParams();
            if(land){ bp.width=(int)(getResources().getDisplayMetrics().widthPixels*0.54f); bp.gravity=Gravity.BOTTOM|Gravity.RIGHT; }
            else{ bp.width=-1; bp.gravity=Gravity.BOTTOM; }
            bottomPanel.setLayoutParams(bp);
            if(scroll!=null) scroll.setLayoutParams(new LinearLayout.LayoutParams(-1,dp(land?38:54))); }
        if(menuBtn!=null){ FrameLayout.LayoutParams mp=(FrameLayout.LayoutParams)menuBtn.getLayoutParams();
            if(land){ mp.gravity=Gravity.BOTTOM|Gravity.LEFT; mp.leftMargin=dp(14); mp.rightMargin=0; mp.bottomMargin=dp(14); }
            else{ mp.gravity=Gravity.BOTTOM|Gravity.RIGHT; mp.rightMargin=dp(14); mp.leftMargin=0; mp.bottomMargin=dp(264); }
            mp.topMargin=0; menuBtn.setLayoutParams(mp); }
        // 核心居中于底栏上方自由区 + 安全区(标注不进底栏/不重叠), 按实测底栏高算, 不写死
        if(rootView!=null) rootView.post(()->{ try{
            float den=getResources().getDisplayMetrics().density;
            int Wpx=getResources().getDisplayMetrics().widthPixels, Hpx=getResources().getDisplayMetrics().heightPixels;
            int panelH=(holo||bottomPanel==null)?0:bottomPanel.getHeight()+dp(10);
            int oyCss=land?0:-(int)(panelH/2f/den);
            int safeB=(int)((Hpx-panelH)/den), safeR=(int)(Wpx/den);
            if(!land&&menuBtn!=null&&panelH>0){ FrameLayout.LayoutParams mp=(FrameLayout.LayoutParams)menuBtn.getLayoutParams();
                mp.bottomMargin=panelH+dp(16); menuBtn.setLayoutParams(mp); }
            int flankPx=(deckOn&&!land)?Math.round(Math.min(96,safeR*0.225f)+16):0;
            corePost("{type:'vizor-silk',hud:"+(land?"true":"false")+",oy:"+oyCss+",ox:"+(land?-80:0)
                +",safe:["+flankPx+",0,"+(safeR-flankPx)+","+safeB+"],snap:false}");
        }catch(Exception ignored){} });
    }
    public void onConfigurationChanged(Configuration c){ super.onConfigurationChanged(c); applyLayout(); }
    protected void onActivityResult(int req,int res,Intent data){ super.onActivityResult(req,res,data); }
    void corePost(String js){ if(coreReady&&core!=null) core.evaluateJavascript("window.postMessage("+js+",'*')",null); }
    /** 目标套件三档色阶：OBSIDIAN(默认) / PAPER / DIM；DIM 核心按规格走 light 组变量并降辉光 */
    void applyGrade(boolean announce){
        gradeIdx=Math.max(0,Math.min(2,sp.getInt("gradeIdx",0)));
        boolean paper=gradeIdx==1, dim=gradeIdx==2;
        corePost("{type:'vizor-silk',grade:'"+(gradeIdx==0?"obsidian":"paper")+"'"+(dim?",gain:1.15":"")+"}");
        if(awaitingView!=null) awaitingView.setTextColor(paper?0xFF2A0706:0xFFFFEFE8);
        if(telemetryView!=null) telemetryView.setTextColor(paper?0x995A2A22:HUD_DIM);
        if(vMarkView!=null) vMarkView.setTextColor(paper?0xFF2A0706:0xFFFFEFE8);
        if(hudLine!=null) hudLine.setBackgroundColor(paper?0x668E0A18:(dim?0x447A6A66:0x66FF3B2A));
        if(telemetryDeck!=null) telemetryDeck.log("GRADE "+GRADE_NAMES[gradeIdx]);
        if(announce) append("景兆","色阶已切到 "+GRADE_NAMES[gradeIdx]+"，先生。");
    }
    /** 目标套件休眠时钟：核心走 dormant 协议 + Orbitron 建筑数字时钟，轻触唤醒 */
    void toggleDormant(){
        if(dormantView!=null){
            final FrameLayout dv=dormantView; dormantView=null; dormantClock=null;
            corePost("{type:'vizor-silk',dormant:false,hud:true}");
            dv.animate().alpha(0f).setDuration(320).withEndAction(()->{
                ViewGroup p=(ViewGroup)dv.getParent(); if(p!=null) p.removeView(dv); }).start();
            return;
        }
        if(rootView==null) return;
        corePost("{type:'vizor-silk',dormant:true,hud:false,grade:'"+(gradeIdx==0?"obsidian":"paper")+"'}");
        FrameLayout d=new FrameLayout(this); d.setBackgroundColor(0xD90A0101);
        TextView clock=new TextView(this); clock.setTextColor(0xFFFFEFE8); hudLabel(clock,0.14f);
        clock.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP,62); clock.setGravity(Gravity.CENTER);
        d.addView(clock,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        TextView hint=tv("轻触唤醒 · VIZOR DORMANT",10,0x99FF8A78); hudLabel(hint,0.24f);
        hint.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams hp=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        hp.bottomMargin=dp(48); d.addView(hint,hp);
        d.setOnClickListener(v->toggleDormant());
        rootView.addView(d,new FrameLayout.LayoutParams(-1,-1));
        dormantView=d; dormantClock=clock; dormantTick();
    }
    void dormantTick(){
        if(dormantClock==null) return;
        dormantClock.setText(new SimpleDateFormat("HH:mm",Locale.CHINA).format(new Date()));
        h.postDelayed(this::dormantTick,1000);
    }
    /** 任务灵动岛：双环扫描语义 + 10 秒琥珀超时预警 + 点击展开时间轴 */
    void updateIsland(String st){
        if(islandView==null) return;
        boolean idle="idle".equals(st);
        islandView.setVisibility(idle?View.GONE:View.VISIBLE);
        String label=idle?"IDLE":"thinking".equals(st)?"THINKING":"speaking".equals(st)?"SPEAKING":"LISTENING";
        long now=System.currentTimeMillis();
        if("idle".equals(st)) taskStartAt=0;
        else if(taskStartAt==0) taskStartAt=now;
        boolean warn=taskStartAt>0&&now-taskStartAt>10000;
        islandView.setText((warn?"▲ ":"◌ ")+"TASK · "+label);
        islandView.setTextColor(warn?0xFFFFC46A:("idle".equals(st)?0xFFFFB3A7:0xFFFF6A4D));
        islandView.setAlpha(warn?(0.72f+0.28f*(float)Math.sin(now/220.0)):1f);
        islandEvents.add(0,new SimpleDateFormat("HH:mm:ss",Locale.CHINA).format(new Date())+"  "+label);
        while(islandEvents.size()>12) islandEvents.remove(islandEvents.size()-1);
        if(warn) h.postDelayed(()->{ if(taskStartAt==now) coreState("idle"); },1500);
    }
    void showIslandTimeline(){
        final Dialog[] dd=new Dialog[1];
        StringBuilder sb=new StringBuilder();
        for(int i=0;i<islandEvents.size();i++) sb.append(islandEvents.get(i)).append(i<islandEvents.size()-1?"\n":"");
        dd[0]=showVizorSheet("ISLAND TIMELINE","任务灵动岛 · 时间轴",
            vizorTextBody(sb.length()==0?"暂无任务记录":sb.toString()),
            vizorFooterBtn("知道了",true,v->{ if(dd[0]!=null) dd[0].dismiss(); }),true);
    }
    long lastCoreStateAt=0;
    void coreState(String st){ long nowMs=System.currentTimeMillis();
        if(st.equals(coreStateName)&&nowMs-lastCoreStateAt<300) return;
        coreStateName=st; lastCoreStateAt=nowMs; corePost("{type:'vizor-silk',state:'"+st+"'}");
        if(telemetryDeck!=null) telemetryDeck.log("STATE "+st);
        updateIsland(st);
        if(awaitingView!=null){ String label="thinking".equals(st)?"THINKING_":"speaking".equals(st)?"SPEAKING_"
            :"listening".equals(st)?"LISTENING_":"AWAITING_";
            awaitingView.setText(label); fitStatusLabel();
            boolean paper=gradeIdx==1;
            awaitingView.setTextColor("idle".equals(st)?(paper?0xFF2A0706:0xFFFFEFE8):(paper?0xFFA0101A:0xFFFF6A4D)); } }
    void menu(){ long nowMs=System.currentTimeMillis(); if(nowMs-lastMenuAt<700) return; lastMenuAt=nowMs;
        String[] items={"功能卡片","智能体全控","地图导航","设置","使用指南","全息模式","娱乐","智能增强","行程规划","生活推荐","任务入口","生成文档","连续对话："+(continuous?"开":"关"),"唤醒词嘿景兆："+(wakeMode?"开":"关"),"主动关心："+(sp.getBoolean("proactive",true)?"开":"关"),"停止播报","核心色阶："+GRADE_NAMES[gradeIdx],"休眠时钟","遥测台："+(deckOn?"开":"关")};
        AlertDialog menuDlg=hudShow(hud("景兆").setAdapter(hudAdapter(items),(d,w)->{ switch(w){
            case 0: Cards.menu(this); break; case 1: Agent.menu(this); break; case 2: openNavTransition(()->Nav.menu(this),false); break;
            case 3: settings(); break; case 4: guide(); break; case 5: toggleHolo(); break;
            case 6: Lane3.menu(this); break; case 7: Lane5.menu(this); break;
            case 8: tripDialog(); break; case 9: recommend(false); break;
            case 10: taskDialog(); break; case 11: docDialog(); break;
            case 12: continuous=!continuous; append("景兆",continuous?"连续对话已开，先生。说完我会自动接着听。":"连续对话已关，先生。"); if(continuous) Voice.listen(this); break;
            case 13: wakeMode=!wakeMode; append("景兆",wakeMode?"唤醒监听已开，先生。前台说「嘿景兆」即可。":"唤醒监听已关，先生。"); if(wakeMode) Voice.listen(this); break;
            case 14: boolean pr=!sp.getBoolean("proactive",true); sp.edit().putBoolean("proactive",pr).apply();
                append("景兆",pr?"主动关心已开，先生。我会适时找您，不会吵您。":"主动关心已关，先生。您喊我我再来。"); break;
            case 15: interruptAll(); break;
            case 16: gradeIdx=(gradeIdx+1)%3; sp.edit().putInt("gradeIdx",gradeIdx).apply(); applyGrade(true); break;
            case 17: toggleDormant(); break;
            case 18: deckOn=!deckOn; if(telemetryDeck!=null) telemetryDeck.invalidate(); applyLayout(); break; } })); staggerList(menuDlg); }
    // 列表入场 stagger: 逐行淡入上移, 省电/减动效时直接呈现
    void staggerList(AlertDialog d){ if(reducedMotion()||d==null) return;
        try{ ListView lv=d.getListView(); if(lv==null) return;
            lv.post(()->{ for(int i=0;i<lv.getChildCount();i++){ View c=lv.getChildAt(i);
                c.setAlpha(0f); c.setTranslationY(dp(14));
                c.animate().alpha(1f).translationY(0f).setStartDelay(Math.min(i,10)*28L).setDuration(260).start(); } });
        }catch(Exception ignored){} }
    void interruptAll(){ gen++; stopThinking(); if(streamConn!=null){ try{streamConn.disconnect();}catch(Exception e){} }
        if(tts!=null) tts.stop(); OfflineTts.stop(); OfflineAsr.stop(); cloudGen++; ttsQueue=0; coreState("idle"); }
    WebView bootView; long lastBootChargeAt=0;
    /** 目标套件 1:1 开机战术简报（透明 WebView 叠在主核心上，不额外开 WebGL 上下文） */
    void bootAnim(){
        coreState("thinking"); corePost("{type:'vizor-silk',impulse:1,tokenRate:.6}");
        if(reducedMotion()||rootView==null){ endBootAnim(); return; }
        try{
            bootView=new WebView(this); bootView.setBackgroundColor(0);
            bootView.getSettings().setJavaScriptEnabled(true);
            bootView.getSettings().setDomStorageEnabled(true);
            bootView.setOverScrollMode(View.OVER_SCROLL_NEVER);
            bootView.addJavascriptInterface(new Object(){
                @android.webkit.JavascriptInterface public void finishBoot(){ h.post(()->endBootAnim()); }
                @android.webkit.JavascriptInterface public void charge(){
                    long t=System.currentTimeMillis(); if(t-lastBootChargeAt<900) return; lastBootChargeAt=t;
                    corePost("{type:'vizor-silk',impulse:1,tokenRate:.65}");
                }
            },"VizorBoot");
            bootView.setWebViewClient(new WebViewClient(){ public void onPageFinished(WebView v,String u){
                v.loadUrl("javascript:window.VizorBootPage&&window.VizorBootPage.start()");
            }});
            rootView.addView(bootView,new FrameLayout.LayoutParams(-1,-1));
            bootView.loadUrl("file:///android_asset/boot.html");
        }catch(Exception e){ endBootAnim(); }
        h.postDelayed(this::endBootAnim,5400); // 兜底，防止页面异常卡住
    }
    void endBootAnim(){
        if(bootView==null) return;
        final WebView bv=bootView; bootView=null;
        coreState("idle"); corePost("{type:'vizor-silk',tokenRate:0}");
        bootBrief();
        bv.animate().alpha(0f).setDuration(420).withEndAction(()->{
            try{ bv.removeJavascriptInterface("VizorBoot"); bv.destroy(); }catch(Exception ignored){}
            ViewGroup p=(ViewGroup)bv.getParent(); if(p!=null) p.removeView(bv);
        }).start();
        h.postDelayed(()->speak(greetText()),900);
    }
    String greetText(){ int hour=Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return hour<6?"夜深了，先生。我在，您还没休息吗？":hour<11?"早上好，先生。景兆已上线，今天有什么安排，我来记下。":
            hour<14?"中午好，先生。景兆已上线。用过午饭了吗？":hour<18?"下午好，先生。景兆已上线，状态还好吗？":
            hour<23?"晚上好，先生。景兆已上线，今天辛苦了。":"夜深了，先生。景兆已上线，该准备休息了。"; }
    void tick(){ tick0(); h.postDelayed(this::tick,30000); }
    void greet(){ append("景兆",greetText()); }
    void append(String who,String s){ streamAnchor=-1; chat.append(who+"："+s+"\n\n");
        if(subtitleView!=null&&"景兆".equals(who)&&s!=null&&!s.trim().isEmpty())
            subtitleView.setText("景兆："+subtitleTail(s));
        scrollChatToBottom(true); }
    JSONArray history(){ try{return new JSONArray(sp.getString("hist","[]"));}catch(Exception e){return new JSONArray();} }
    void saveHist(String role,String content){ JSONArray a=history();
        try{a.put(new JSONObject().put("role",role).put("content",content));}catch(Exception e){}
        while(a.length()>100) a.remove(0);
        sp.edit().putString("hist",a.toString()).apply(); }
    String prefsText(){ return sp.getString("prefs",""); }
    String partOfDay(int hour){ return hour<5?"深夜":hour<8?"清晨":hour<11?"上午":hour<14?"中午":hour<17?"下午":hour<19?"傍晚":hour<23?"夜里":"深夜"; }
    int batteryPct(){ Intent bi=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        return bi!=null?bi.getIntExtra(BatteryManager.EXTRA_LEVEL,-1):-1; }
    String pendingRemindersText(){ try{ JSONArray ra=new JSONArray(sp.getString("reminders","[]"));
        StringBuilder sb=new StringBuilder(); long now=System.currentTimeMillis();
        for(int i=0;i<ra.length();i++){ JSONObject o=ra.getJSONObject(i); long at=o.optLong("at",0);
            if(at>now&&at<now+86400000L){ if(sb.length()>0)sb.append("；");
                sb.append(Math.max(1,(at-now)/60000)).append("分钟后 ").append(o.optString("text","")); } }
        return sb.toString(); }catch(Exception e){ return ""; } }
    String buildSystemCtx(){ Calendar cal=Calendar.getInstance(); int hour=cal.get(Calendar.HOUR_OF_DAY);
        long days=(System.currentTimeMillis()-sp.getLong("first",System.currentTimeMillis()))/86400000+1;
        StringBuilder sb=new StringBuilder(PERSONA);
        sb.append("\n\n【当前状态】").append(new SimpleDateFormat("yyyy年MM月dd日 EEEE HH:mm",Locale.CHINA).format(new Date()))
          .append("，").append(partOfDay(hour)).append("；地点").append(sp.getString("city","南昌"))
          .append("；陪伴第").append(days).append("天");
        long last=sp.getLong("lastActive",0), gapMin=last==0?-1:(System.currentTimeMillis()-last)/60000;
        if(gapMin>=120) sb.append("；距上次互动约").append(gapMin>=1440?(gapMin/1440+"天"):(gapMin/60+"小时"));
        sb.append("；先生情绪倾向：").append(emotion);
        int pct=batteryPct(); if(pct>=0) sb.append("；手机电量").append(pct).append("%");
        String prefs=prefsText().trim();
        if(!prefs.isEmpty()){ if(prefs.length()>360) prefs=prefs.substring(prefs.length()-360);
            sb.append("\n【先生档案】").append(prefs.replace("\n","；")); }
        String rem=pendingRemindersText(); if(!rem.isEmpty()) sb.append("\n【待办提醒】").append(rem);
        sb.append(Agent.contextForPrompt(this));
        return sb.toString(); }
    void putHistory(JSONArray msgs) throws Exception{ JSONArray hist=history(); int budget=3000, from=Math.max(0,hist.length()-12);
        ArrayList<JSONObject> picked=new ArrayList<>();
        for(int i=hist.length()-1;i>=from;i--){ JSONObject m=hist.getJSONObject(i);
            String c=m.optString("content",""); if(c.length()>300) c=c.substring(0,300)+"…";
            if(budget-c.length()<0&&!picked.isEmpty()) break; budget-=c.length();
            picked.add(0,new JSONObject().put("role",m.optString("role","user")).put("content",c)); }
        for(JSONObject m:picked) msgs.put(m); }
    static java.util.LinkedHashMap<String,String> HOTWORDS=null;
    /** 加载原作者 jingzhao-voice 的 exact 热词表（assets/hotwords.json），只对正确词做一次替换 */
    void loadHotwords(){ if(HOTWORDS!=null) return;
        HOTWORDS=new java.util.LinkedHashMap<>();
        try{ JSONObject j=new JSONObject(new String(readAll(getAssets().open("hotwords.json")),"UTF-8"));
            JSONObject exact=j.optJSONObject("exact");
            if(exact!=null) for(Iterator<String> it=exact.keys();it.hasNext();){
                String k=it.next(), v=exact.optString(k,"");
                if(!k.isEmpty()&&!v.isEmpty()&&!k.equals(v)) HOTWORDS.put(k,v);
            } }catch(Exception ignored){}
        if(HOTWORDS.isEmpty()){
            HOTWORDS.put("景召","景兆"); HOTWORDS.put("景照","景兆"); HOTWORDS.put("京兆","景兆");
            HOTWORDS.put("海尔墨斯","Hermes"); HOTWORDS.put("维佐","VIZOR"); HOTWORDS.put("迷你麦克斯","MiniMax");
        } }
    String hotfix(String t){ if(t==null) return "";
        loadHotwords();
        for(java.util.Map.Entry<String,String> e:HOTWORDS.entrySet()) t=t.replace(e.getKey(),e.getValue());
        return t; }
    void proactiveTick(){ h.postDelayed(this::proactiveTick,60000);
        if(!sp.getBoolean("proactive",true)||holo) return;
        long now=System.currentTimeMillis(); Calendar cal=Calendar.getInstance(); int hour=cal.get(Calendar.HOUR_OF_DAY);
        String day=new SimpleDateFormat("yyyyMMdd",Locale.CHINA).format(new Date());
        int count=sp.getInt("proCount"+day,0); long lastPro=sp.getLong("lastProactive",0);
        if(count>=3||now-lastPro<2*3600000L) return;
        long last=sp.getLong("lastActive",0); String msg=null;
        if((hour>=23||hour<5)&&!day.equals(sp.getString("proNight",""))){
            msg="先生，夜深了。我在这儿守着，您早点休息，明天我还在。"; sp.edit().putString("proNight",day).apply(); }
        else if(hour>=8&&hour<10&&!day.equals(sp.getString("proMorning",""))){
            msg="早上好，先生。"+new SimpleDateFormat("HH:mm",Locale.CHINA).format(new Date())+"，南昌。今天有什么安排，我来记下。";
            sp.edit().putString("proMorning",day).apply(); }
        else if(last>0&&now-last>45*60000L&&hour>=9&&hour<22){
            msg="先生，好一会儿没说话了。状态还好吗？需要我选首歌，还是陪您聊两句。"; }
        else if(batteryPct()>=0&&batteryPct()<20&&!day.equals(sp.getString("proBatt",""))){
            msg="先生，手机电量只剩百分之"+batteryPct()+"了。记得充电，我守着。"; sp.edit().putString("proBatt",day).apply(); }
        if(msg!=null){ sp.edit().putLong("lastProactive",now).putInt("proCount"+day,count+1).apply();
            corePost("{type:'vizor-silk',impulse:1}"); reply(msg); } }
    void extractPref(String s){
        Matcher dm=Pattern.compile("(?:常喝|喜欢喝|爱喝)([^，。,. ]{1,12})").matcher(s);
        if(dm.find()) sp.edit().putString("drinkPref",dm.group(1)).apply();
        Matcher fm=Pattern.compile("(?:常吃|喜欢吃|爱吃)([^，。,. ]{1,12})").matcher(s);
        if(fm.find()) sp.edit().putString("foodPref",fm.group(1)).apply();
        String[] keys={"我喜欢","我不喜欢","记住","我每天","我一般","提醒我","常喝","常吃"};
        for(String k:keys) if(s.contains(k)){ String cur=prefsText();
            if(!cur.contains(s)) sp.edit().putString("prefs",cur+"\n"+s).apply(); break; } }
    void detectEmotion(String s){ if(s.matches(".*(开心|高兴|太好了|哈哈).*"))emotion="开心";
        else if(s.matches(".*(累|困|疲惫|没睡).*"))emotion="疲惫";
        else if(s.matches(".*(难过|低落|不开心|想哭).*"))emotion="低落";
        else if(s.matches(".*(焦虑|紧张|压力|担心).*"))emotion="焦虑";
        else if(s.matches(".*(专注|工作|学习).*"))emotion="专注"; }
    void onVoiceText(String t){
        if(translateMode){ Agent.translateEarphone(this,t); return; }
        if(wakeMode&&!continuous){ if(t.contains("景兆")){ String rest=t.replaceAll(".*景兆[，,]?","").trim();
            if(rest.length()>=1) ask(rest); else reply("我在，先生。您说，我听着。"); }
            else maybeContinue(); }
        else ask(t); }
    long lastVoicePulseAt=0;
    void onVoiceLevel(float level){ // 语音驱动核心内部辉光(节流), 绝不缩放整个页面
        long nowMs=System.currentTimeMillis();
        if(level>0.35f&&nowMs-lastVoicePulseAt>180){ lastVoicePulseAt=nowMs;
            corePost("{type:'vizor-silk',impulse:"+(0.3f+level*0.7f)+"}"); } }
    void cycleMorph(){ String[] names={"莫比乌斯","立环","光环","无限","散开","聚能"};
        morphIdx=(morphIdx+1)%names.length;
        corePost("{type:'vizor-silk',morph:"+morphIdx+",impulse:1}"); // core.html 已认 morph 序号(含散开/聚能),不再点隐藏 dock
        append("景兆","核心形态切换："+names[morphIdx]+"，先生。"); speak("形态切换，"+names[morphIdx]+"。"); }
    // 语音直达: 打开/开启/进入 + 功能名 -> 直接进对应功能(唤醒词后同样走 ask)
    boolean voiceOpen(String s){
        String t=s.replaceAll("[，。,.！!？?\\s]","");
        boolean open=t.contains("打开")||t.contains("开启")||t.contains("进入")||t.contains("调出")||t.contains("看看");
        if(!open) return false;
        if(t.contains("地图")||t.contains("导航")){ reply("地图打开了，先生。红色粒子地图，拖动旋转，双指缩放。");
            openNavTransition(()->Nav.open(this,"")); return true; }
        if(t.contains("功能卡片")||t.contains("卡片墙")){ reply("功能卡片打开了，先生。"); Cards.menu(this); return true; }
        if(t.contains("娱乐")){ Lane3.menu(this); return true; }
        if(t.contains("智能增强")||t.contains("新闻")){ Lane5.menu(this); return true; }
        if(t.contains("全控")||t.contains("智能体")){ Agent.menu(this); return true; }
        if(t.contains("设置")){ reply("设置打开了，先生。"); settings(); return true; }
        if(t.contains("指南")||t.contains("帮助")){ guide(); return true; }
        if(t.contains("全息")){ toggleHolo(); return true; }
        if(t.contains("行程")){ tripDialog(); return true; }
        if(t.contains("任务")){ taskDialog(); return true; }
        if(t.contains("文档")){ docDialog(); return true; }
        if(t.contains("文件")){ Lane5.handle(this,"我的文件"); return true; }
        return false;
    }
    /** 安静口令（上课/睡觉/吃饭）：先设安静再回复，Tts.quietReason 据此收声 */
    boolean quietCmd(String t){
        long now=System.currentTimeMillis();
        if(t.contains("可以说话了")||t.contains("取消安静")||t.contains("退出安静")
                ||t.contains("关掉安静")||t.contains("安静模式关")){
            sp.edit().putLong("quietUntil",0).putLong("mealUntil",0).apply();
            reply("好的，先生。声音恢复了，我照常陪您说话。"); return true; }
        if(t.contains("关掉上课静音")||t.contains("上课可以出声")||t.contains("不用上课静音")){
            sp.edit().putBoolean("quietClassHours",false).apply();
            reply("记下了，先生。以后工作日上课时段我也照常出声；但勿扰和静音我还是会尊重，那是您亲手定的。想恢复就说「打开上课静音」。"); return true; }
        if(t.contains("打开上课静音")||t.contains("上课别出声")){
            sp.edit().putBoolean("quietClassHours",true).apply();
            reply("好的，先生。工作日上课时段我只留文字、不主动出声；您喊我我还是会答，戴耳机也照常。"); return true; }
        if(t.contains("明天")||t.contains("后天")||t.contains("日程")||t.contains("提醒")||t.contains("闹钟")) return false;
        if(t.length()<=12&&(t.contains("我睡了")||t.contains("睡觉了")||t.contains("去睡觉")||t.contains("晚安"))){
            Calendar c=Calendar.getInstance(); c.set(Calendar.HOUR_OF_DAY,7); c.set(Calendar.MINUTE,0);
            c.set(Calendar.SECOND,0); c.set(Calendar.MILLISECOND,0);
            if(c.getTimeInMillis()<=now) c.add(Calendar.DAY_OF_YEAR,1);
            sp.edit().putLong("quietUntil",c.getTimeInMillis()).apply();
            reply("晚安，先生。明早七点前我把声音收起来，提醒也只发静默通知，您安心睡。夜里醒了喊我，文字我都在；想出声就说「可以说话了」。"); return true; }
        if(t.length()<=12&&(t.contains("上课了")||t.contains("上课模式")||t.contains("去上课")||t.contains("开会了")||t.contains("安静模式"))){
            long mins=t.contains("安静模式")?120:t.contains("开会")?60:50;
            sp.edit().putLong("quietUntil",now+mins*60000L).apply();
            reply("好的，先生。接下来约"+mins+"分钟我不出声，话都写在屏幕上，提醒也只发静默通知。下课了说「可以说话了」我就回来。"); return true; }
        if(t.length()<=12&&(t.contains("我在吃饭")||t.contains("吃饭模式")||t.contains("去吃饭了")||t.contains("吃饭去了"))){
            sp.edit().putLong("mealUntil",now+45*60000L).apply();
            reply("先生慢慢吃。接下来约45分钟我不主动出声打扰，提醒只震动不响铃；您喊我我再答，声音也放轻些。吃完说「可以说话了」即可。"); return true; }
        return false;
    }
    void ask(String s){ Agent.onUserTurn(this,s); sp.edit().putLong("lastActive",System.currentTimeMillis()).apply(); append("先生",s); saveHist("user",s); extractPref(s); detectEmotion(s);
        if(s.contains("景兆")&&(s.contains("嘿")||s.contains("你好"))&&s.length()<10){ reply("我在，先生。您说，我听着。"); return; }
        if(s.equals("停")||s.contains("别说了")||s.contains("停一下")){ if(tts!=null)tts.stop(); append("景兆","好的，先生，我停下了。"); return; }
        if(voiceOpen(s)) return;
        String ag=Agent.handle(this,s); if(ag!=null){ if(!ag.isEmpty()) reply(ag); return; }
        if(quietCmd(s)) return;
        if(isNavIntent(s)){ openNavTransition(()->{ if(!Nav.handle(this,s)) askAfterNav(s); }); return; }
        if(Nav.handle(this,s)) return;
        askAfterNav(s); }
    // 与 Nav.handle 同口径的导航意图预判(只为决定是否播转场; 真正处理仍是 Nav.handle)
    boolean isNavIntent(String s){ String t=s.trim().replaceAll("[。！？!?]+$","");
        return t.equals("打开地图")||t.equals("看地图")||t.equals("地图")||t.equals("地图导航")||t.equals("导航")
            ||t.contains("打开地图")||t.contains("打开导航")
            ||t.matches("^(请|帮我|麻烦)?(导航去|导航到|带我去|带我到|路线到).+")
            ||t.matches("^去.+?(怎么走|的路线)$")||t.matches("^怎么去.+")||t.matches("^到.+?的路线$")
            ||t.matches("^.+?怎么走$")
            ||(!t.contains("推荐")&&t.matches(".*(附近的|附近有|附近|周边的|周边).+?吗?$")); }
    void askAfterNav(String s){
        if(Lane3.handle(this,s)) return;
        if(Lane5.handle(this,s)) return;
        String dev=deviceCmd(s); if(dev!=null){ reply(dev); return; }
        if(handleReminder(s)) return;
        if(s.contains("换一个")||s.contains("换单")||s.contains("换一杯")||s.contains("换一份")){ recommend(true); return; }
        if(s.contains("推荐")&&(s.contains("喝")||s.contains("吃")||s.contains("附近")||s.contains("点什么"))){ recommend(false); return; }
        if(isTrip(s)){ tripPlan(s); return; }
        if(s.startsWith("生成文档")||s.startsWith("写文档")||s.startsWith("做文档")){ genDoc(s.replaceAll("^(生成文档|写文档|做文档)[:：]?","").trim()); return; }
        if(s.startsWith("任务")||s.contains("帮我重构")||s.contains("帮我部署")||s.contains("扫描一下")){ runTask(s); return; }
        streamAsk(s); }
    void reply(String r){ r=Agent.withFollowUp(this,r); stopThinking(); applyEmotion(); coreState("speaking"); append("景兆",r); saveHist("assistant",r); speak(r); tick0(); Agent.armSilenceWatch(this);
        h.postDelayed(()->coreState("idle"),Math.max(2500,r.length()*220)); }
    void applyEmotion(){ String f; switch(emotion){case "开心":f="hue-rotate(45deg) saturate(1.3)";break;
        case "低落":f="hue-rotate(230deg) saturate(.8)";break; case "焦虑":f="hue-rotate(300deg)";break;
        case "疲惫":f="hue-rotate(180deg) brightness(1.1)";break; case "专注":f="hue-rotate(110deg)";break;
        default:f="none";}
        if(core!=null) core.evaluateJavascript("document.querySelectorAll('canvas').forEach(c=>c.style.filter='"+f+"')",null); }
    void streamAsk(String s){ final int myGen=++gen; coreState("thinking"); ttftMs=-1;
        String key=sp.getString("key",""), base=sp.getString("base","https://developer.amd.com.cn/radeon/api/v1"), model=sp.getString("model","DeepSeek-V4.1-Flash-1214");
        if(key.isEmpty()||sp.getBoolean("localMode",false)){ reply(localReply(s)); maybeContinue(); return; }
        append("景兆",""); startThinking(myGen);
        final StringBuilder full=new StringBuilder(); final StringBuilder sentBuf=new StringBuilder();
        new Thread(()->{ long t0=System.currentTimeMillis(); boolean first=true;
            HttpURLConnection c=null; BufferedReader br=null;
            JSONArray msgs=new JSONArray(); LinkedHashMap<Integer,JSONObject> toolCalls=new LinkedHashMap<>();
            try{ String url=base.replaceAll("/+$",""); if(!url.endsWith("/chat/completions")) url+="/chat/completions";
                JSONObject body=new JSONObject(); body.put("model",model); body.put("stream",true);
                String ctx=buildSystemCtx();
                msgs.put(new JSONObject().put("role","system").put("content",ctx));
                putHistory(msgs);
                body.put("messages",msgs);
                c=(HttpURLConnection)new URL(url).openConnection(); streamConn=c;
                c.setRequestMethod("POST"); c.setConnectTimeout(15000); c.setReadTimeout(60000);
                c.setRequestProperty("Content-Type","application/json"); c.setRequestProperty("Authorization","Bearer "+key); c.setDoOutput(true);
                c.getOutputStream().write(body.toString().getBytes("UTF-8"));
                int code=c.getResponseCode();
                if(code>=400) throw new Exception("HTTP "+code);
                br=new BufferedReader(new InputStreamReader(c.getInputStream(),"UTF-8"));
                String line; boolean any=false;
                while((line=br.readLine())!=null){ if(myGen!=gen) return;
                    if(!line.startsWith("data:")) continue; String d=line.substring(5).trim();
                    if(d.equals("[DONE]")) break;
                    try{ JSONObject j=new JSONObject(d);
                        JSONObject u=j.optJSONObject("usage");
                        if(u!=null) sp.edit().putLong("tokens",sp.getLong("tokens",0)+u.optLong("total_tokens",0)).apply();
                        JSONArray ch=j.optJSONArray("choices"); if(ch==null||ch.length()==0) continue;
                        JSONObject delta=ch.getJSONObject(0).optJSONObject("delta"); if(delta==null) continue;
                        /* OpenAI 兼容 tool_calls 分片累积（按 index 合并 id/name/arguments） */
                        JSONArray tcs=delta.optJSONArray("tool_calls");
                        if(tcs!=null) for(int ti=0;ti<tcs.length();ti++){
                            JSONObject tc=tcs.optJSONObject(ti); if(tc==null) continue;
                            int idx=tc.optInt("index",ti);
                            JSONObject slot=toolCalls.get(idx);
                            if(slot==null){ slot=new JSONObject().put("id",tc.optString("id","call_"+idx))
                                .put("type","function").put("function",new JSONObject().put("name","").put("arguments",""));
                                toolCalls.put(idx,slot); }
                            JSONObject fn=tc.optJSONObject("function");
                            if(fn!=null){ JSONObject sf=slot.getJSONObject("function");
                                String nm=fn.optString("name",""); if(!nm.isEmpty()) sf.put("name",nm);
                                String ag=fn.optString("arguments",""); if(!ag.isEmpty()) sf.put("arguments",sf.optString("arguments","")+ag); }
                        }
                        String piece=delta.optString("content",""); if(piece.isEmpty()) continue;
                        any=true; if(ttftMs<0) ttftMs=System.currentTimeMillis()-t0;
                        full.append(piece); sentBuf.append(piece);
                        scheduleStreamUi(full.toString(),myGen);
                        String buf=sentBuf.toString(); int cut=-1;
                        for(int i=buf.length()-1;i>=0;i--){ char ch2=buf.charAt(i);
                            if("。！？；\n".indexOf(ch2)>=0){ cut=i; break; } if(first&&i>=10&&"，。、".indexOf(ch2)>=0){ cut=i; break; } }
                        if(cut<0&&buf.length()>(first?18:42)) cut=(first?17:41);
                        if(cut>=0){ String sentence=buf.substring(0,cut+1).trim();
                            sentBuf.delete(0,cut+1);
                            if(!sentence.isEmpty()){ final boolean f=first; first=false;
                                h.post(()->{ if(myGen==gen){ coreState("speaking"); speakQueue(sentence,f); } }); } }
                    }catch(Exception e){} }
                if(!any && toolCalls.isEmpty()) throw new Exception("empty stream");
                String rest=sentBuf.toString().trim();
                if(!rest.isEmpty()){ final boolean f=first; h.post(()->{ if(myGen==gen) speakQueue(rest,f); }); }
                flushStreamUi(full.toString(),myGen);
                lastApiMs=System.currentTimeMillis()-t0;
                sp.edit().putLong("calls",sp.getLong("calls",0)+1).apply();
                if(!toolCalls.isEmpty()){
                    JSONArray follow=new JSONArray(msgs.toString());
                    follow.put(new JSONObject().put("role","assistant").put("content",full.toString())
                        .put("tool_calls",new JSONArray(new ArrayList<>(toolCalls.values()))));
                    ArrayList<String> results=new ArrayList<>();
                    for(JSONObject tc:toolCalls.values()){
                        JSONObject fn=tc.optJSONObject("function");
                        String nm=fn==null?"":fn.optString("name","");
                        String ag=fn==null?"":fn.optString("arguments","");
                        String res=executeTool(nm,ag);
                        results.add(res);
                        follow.put(new JSONObject().put("role","tool").put("tool_call_id",tc.optString("id",""))
                            .put("name",nm).put("content",res));
                    }
                    final ArrayList<String> fRes=results;
                    h.post(()->{ if(myGen==gen) appendToolChain(toolCalls,fRes); });
                    String answer=callApiMessages(follow,key,base,model);
                    if(myGen!=gen) return;
                    if(!answer.isEmpty()){
                        full.setLength(0); full.append(answer); flushStreamUi(answer,myGen);
                        final String fin=answer;
                        h.post(()->{ if(myGen!=gen) return; coreState("speaking"); append("景兆",fin);
                            saveHist("assistant",fin); speak(fin); tick0(); Agent.onReplyDone(this,s,fin); });
                    } else h.post(()->{ if(myGen==gen) coreState("idle"); });
                } else h.post(()->{ if(myGen!=gen) return; saveHist("assistant",full.toString()); applyEmotion(); tick0(); Agent.onReplyDone(this,s,full.toString()); });
            }catch(Exception e){ if(myGen!=gen) return;
                flushStreamUi(full.toString(),myGen);
                if(full.length()==0){ String r=callApi(s); h.post(()->{ if(myGen!=gen) return; setLastChat(r); saveHist("assistant",r); speak(r); }); }
                    else h.post(()->{ append("景兆","（先生，连接中断了，我先说到这里。）"); maybeContinue(); });
            }finally{
                if(br!=null) try{ br.close(); }catch(Exception ignored){}
                if(c!=null) try{ c.disconnect(); }catch(Exception ignored){}
                if(streamConn==c) streamConn=null;
            }
        }).start(); }
    /** 模型 tool_calls 白名单：只映射本机已有的安全能力，不执行任意命令 */
    String executeTool(String name,String args){
        try{
            String n=name==null?"":name.toLowerCase(), q=args==null?"":args;
            try{ JSONObject j=new JSONObject(q);
                q=j.optString("query",j.optString("text",j.optString("command",j.optString("target",q)))); }catch(Exception ignored){}
            if(q.length()>200) q=q.substring(0,200);
            if(n.contains("device")||n.contains("app")||n.contains("torch")||n.contains("volume")
               ||n.contains("battery")||n.contains("reminder")||n.contains("control")){
                String r=deviceCmd(q);
                return r!=null?r:"设备指令未匹配："+q;
            }
            if(n.contains("memory")||n.contains("pref")){
                if(q.contains("记住")||q.contains("喜欢")){ extractPref(q); return "已记下偏好："+q; }
                String p=prefsText().trim(); return p.isEmpty()?"暂无偏好记录":p;
            }
            if(n.contains("telemetry")||n.contains("status")||n.contains("health")){
                String r=Agent.handle(this,q); return r!=null?r:buildSystemCtx(); }
            if(n.contains("agent")||n.contains("screen")||n.contains("nav")){
                String r=Agent.handle(this,q); return r!=null?r:"全控能力需要开启无障碍服务"; }
            return "未授权的工具："+n;
        }catch(Exception e){ return "工具执行失败："+e.getMessage(); }
    }
    /** 竖向工具语义链：显示模型发起的工具与本机执行结果，并给核心一次光脉冲 */
    void appendToolChain(LinkedHashMap<Integer,JSONObject> calls,ArrayList<String> results){
        if(calls==null||calls.isEmpty()) return;
        StringBuilder sb=new StringBuilder("⌘ TOOL CHAIN");
        int i=0;
        for(JSONObject tc:calls.values()){
            JSONObject fn=tc.optJSONObject("function");
            String nm=fn==null?tc.optString("name","tool"):fn.optString("name","tool");
            String ag=fn==null?tc.optString("arguments",""):fn.optString("arguments","");
            if(ag.length()>56) ag=ag.substring(0,53)+"…";
            String res=i<results.size()?results.get(i):"";
            if(res.length()>84) res=res.substring(0,81)+"…";
            sb.append("\n├─ ").append(nm).append(ag.isEmpty()?"":" · "+ag)
              .append("\n└─ ").append(res.replace("\n"," "));
            i++;
        }
        append("景兆",sb.toString());
        if(telemetryDeck!=null) telemetryDeck.log("TOOL "+sb.toString().replace("\n"," "));
        corePost("{type:'vizor-silk',impulse:1,tokenRate:.7}");
    }
    String callApiMessages(JSONArray msgs,String key,String base,String model){
        HttpURLConnection c=null;
        try{ String url=base.replaceAll("/+$",""); if(!url.endsWith("/chat/completions")) url+="/chat/completions";
            JSONObject body=new JSONObject(); body.put("model",model); body.put("stream",false); body.put("messages",msgs);
            c=(HttpURLConnection)new URL(url).openConnection();
            c.setRequestMethod("POST"); c.setConnectTimeout(15000); c.setReadTimeout(60000);
            c.setRequestProperty("Content-Type","application/json"); c.setRequestProperty("Authorization","Bearer "+key); c.setDoOutput(true);
            c.getOutputStream().write(body.toString().getBytes("UTF-8"));
            InputStream in=c.getResponseCode()<400?c.getInputStream():c.getErrorStream();
            JSONObject j=new JSONObject(new String(readAll(in),"UTF-8"));
            JSONObject u=j.optJSONObject("usage");
            if(u!=null) sp.edit().putLong("tokens",sp.getLong("tokens",0)+u.optLong("total_tokens",0)).apply();
            return j.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content","").trim();
        }catch(Exception e){ return ""; }
        finally{ if(c!=null) try{ c.disconnect(); }catch(Exception ignored){} }
    }
    String pendingStreamSnap=null; int pendingStreamGen=-1; long lastStreamUiAt=0; boolean streamUiQueued=false;
    void scheduleStreamUi(String snap,int myGen){           // 流式节流: 只保留最新快照, 80ms 合并一次
        pendingStreamSnap=snap; pendingStreamGen=myGen;
        long nowMs=System.currentTimeMillis();
        if(nowMs-lastStreamUiAt>=80){ lastStreamUiAt=nowMs; final String s2=snap;
            h.post(()->{ if(myGen==gen) setLastChat(s2); }); }
        else if(!streamUiQueued){ streamUiQueued=true;
            h.postDelayed(()->{ streamUiQueued=false; lastStreamUiAt=System.currentTimeMillis();
                if(pendingStreamGen==gen&&pendingStreamSnap!=null) setLastChat(pendingStreamSnap); },
                80-(nowMs-lastStreamUiAt)); } }
    void flushStreamUi(String snap,int myGen){ pendingStreamSnap=snap; pendingStreamGen=myGen;
        lastStreamUiAt=System.currentTimeMillis();
        h.post(()->{ if(myGen==gen&&snap!=null&&!snap.isEmpty()) setLastChat(snap); }); }
    void setLastChat(String snap){ stopThinking(); setLastChatRaw(snap); }
    void setLastChatRaw(String snap){ // 流式增量: 只替换锚点后的尾巴, 历史不整篇 setText 重排
        CharSequence cur=chat.getText();
        if(streamAnchor<0||streamAnchor>cur.length()){
            int idx=cur.toString().lastIndexOf("景兆：");
            streamAnchor=idx>=0?idx:cur.length(); }
        String tail="景兆："+(snap==null?"":snap)+"\n\n";
        if(cur instanceof android.text.Editable)
            ((android.text.Editable)cur).replace(streamAnchor,cur.length(),tail);
        else chat.setText(cur.subSequence(0,streamAnchor).toString()+tail,TextView.BufferType.EDITABLE);
        if(subtitleView!=null&&snap!=null&&!snap.trim().isEmpty())
            subtitleView.setText("景兆："+subtitleTail(snap));
        scrollChatToBottom(false); }
    // 加载态：首字到达前「思考中」呼吸点，首字/打断/回复即停
    void startThinking(final int myGen){ thinkingUi=true; thinkStep=0;
        final String[] dots={"思考中 ·","思考中 · ·","思考中 · · ·"};
        h.post(new Runnable(){ public void run(){
            if(!thinkingUi||myGen!=gen) return;
            setLastChatRaw(dots[thinkStep++%dots.length]);
            h.postDelayed(this,450); } }); }
    void stopThinking(){ thinkingUi=false; }
    void maybeContinue(){ if(continuous||wakeMode) h.postDelayed(()->{ if(continuous||wakeMode) Voice.listen(this); },3500); }

    String cityEn(){ String c=sp.getString("city","南昌");
        return "南昌".equals(c)?"NANCHANG CHINA":c.toUpperCase(Locale.US)+" CHINA"; }
    void tick0(){ if(status==null) return;
        long days=(System.currentTimeMillis()-sp.getLong("first",System.currentTimeMillis()))/86400000+1;
        String hm=new SimpleDateFormat("HH:mm",Locale.CHINA).format(new Date());
        status.setText("TELEMETRY · "+new SimpleDateFormat("MM-dd EEE",Locale.US).format(new Date())+" "+hm
            +" · MOOD "+emotion+(continuous?" · LIVE":"")+" · DAY "+days
            +"\nMEM "+history().length()+" · ASR "+(lastAsrMs<0?"--":lastAsrMs+"MS")
            +" · TTFT "+(ttftMs<0?"--":ttftMs+"MS")+" · TTS "+(lastTtsMs<0?"--":lastTtsMs+"MS"));
        if(telemetryView!=null){ int pct=batteryPct();
            telemetryView.setText("TELEMETRY / "+cityEn()
                +"\n"+hm+" · MOOD "+emotion+(pct>=0?" · BATT "+pct+"%":"")); } }
    String callApi(String s){ long t0=System.currentTimeMillis(); String r=callApi0(s); lastApiMs=System.currentTimeMillis()-t0; return r; }
    String callApi0(String s){ String key=sp.getString("key",""), base=sp.getString("base","https://developer.amd.com.cn/radeon/api/v1"),
        model=sp.getString("model","DeepSeek-V4.1-Flash-1214");
        if(key.isEmpty()||sp.getBoolean("localMode",false)) return localReply(s);
        try{ String url=base.replaceAll("/+$",""); if(!url.endsWith("/chat/completions")) url+="/chat/completions";
            JSONObject body=new JSONObject(); body.put("model",model);
            JSONArray msgs=new JSONArray();
            String ctx=buildSystemCtx();
            msgs.put(new JSONObject().put("role","system").put("content",ctx));
            putHistory(msgs);
            JSONArray hist2=history(); String lastC=hist2.length()>0?hist2.getJSONObject(hist2.length()-1).optString("content",""):"";
            if(s!=null&&!s.isEmpty()&&!s.equals(lastC)) msgs.put(new JSONObject().put("role","user").put("content",s));
            body.put("messages",msgs);
            HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();
            c.setRequestMethod("POST"); c.setConnectTimeout(15000); c.setReadTimeout(60000);
            c.setRequestProperty("Content-Type","application/json");
            c.setRequestProperty("Authorization","Bearer "+key); c.setDoOutput(true);
            c.getOutputStream().write(body.toString().getBytes("UTF-8"));
            InputStream in=c.getResponseCode()<400?c.getInputStream():c.getErrorStream();
            String resp=new String(readAll(in),"UTF-8");
            JSONObject j=new JSONObject(resp);
            try{ JSONObject u=j.optJSONObject("usage"); long tot=u!=null?u.optLong("total_tokens",0):0;
                sp.edit().putLong("calls",sp.getLong("calls",0)+1).putLong("tokens",sp.getLong("tokens",0)+tot).apply(); }catch(Exception e){}
            return j.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content").trim();
        }catch(Exception e){ return localReply(s)+"\n（先生，API 暂时没接通，我先本地陪您。检查一下设置里的地址和 key。）"; } }
    byte[] readAll(InputStream in)throws Exception{ ByteArrayOutputStream o=new ByteArrayOutputStream();
        byte[] buf=new byte[8192]; int n; while((n=in.read(buf))>0)o.write(buf,0,n); return o.toByteArray(); }
    String localReply(String s){ String time=new SimpleDateFormat("HH:mm",Locale.CHINA).format(new Date());
        int hour=Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        if(s.contains("晚安")||s.contains("睡了")) return "晚安，先生。好好休息，明天我还在。";
        if(s.contains("几点")||s.contains("现在几点")) return "先生，现在是 "+time+"，"+partOfDay(hour)+"。";
        if(s.contains("你好")||s.contains("在吗")) return "我在，先生。您说，我听着。";
        if(s.contains("谢谢")) return "应该的，先生。您有事随时喊我。";
        if(emotion.equals("疲惫")) return "先生，您听起来有些累了。先喝口水，休息十分钟，我在这儿守着。";
        if(emotion.equals("低落")||emotion.equals("焦虑")) return "先生，我在。慢慢说，发生了什么，我陪您一起理。";
        if(emotion.equals("开心")) return "听您高兴，我也放心。先生，这份好心情值得记下来。";
        if(s.contains("喜欢")||s.contains("记住")) return "记下了，先生。以后我会照这个来安排。";
        if(s.contains("累")) return "先生，累了就歇一会儿。我给您选首慢歌，还是陪您说说话。";
        return "我在，先生。您说的我都记着。想让我更聪明，去设置里填上 API 地址和 key 就好。"; }
    void speak(String s){ speakQueue(s,true); }
    void speakQueue(String s,boolean flush){ speakStart=System.currentTimeMillis();
        if(Tts.speak(this,s,flush)) return;
        String clean=s.replaceAll("https?://\\S+","").replaceAll("[#*>`]","").trim(); if(clean.isEmpty()) return;
        if(!sp.getString("ttsBase","").isEmpty()&&!sp.getString("ttsKey","").isEmpty()){ cloudSpeak(clean); return; }
        if(ttsOk){ float pf=1f,rf=1f;
            switch(emotion){case "开心":pf=1.05f;rf=1.05f;break;case "低落":pf=0.92f;rf=0.88f;break;
                case "焦虑":pf=0.95f;rf=0.9f;break;case "疲惫":pf=0.9f;rf=0.85f;break;case "专注":pf=0.98f;rf=0.95f;break;}
            tts.setPitch(Math.max(0.5f,Math.min(1.8f,sp.getFloat("pitch",0.9f)*pf)));
            tts.setSpeechRate(Math.max(0.5f,Math.min(1.8f,sp.getFloat("rate",0.95f)*rf))); }
        if(!ttsOk){ pendingSpeak=clean; return; }
        ensureVolume();
        int mode=flush?TextToSpeech.QUEUE_FLUSH:TextToSpeech.QUEUE_ADD;
        if(flush) ttsQueue=0;
        for(String part: clean.split("(?<=[。！？；])")){ if(part.trim().isEmpty()) continue;
            ttsQueue++;
            int r=tts.speak(part.trim(),mode,null,"hermes"+System.nanoTime());
            mode=TextToSpeech.QUEUE_ADD;
            if(r==TextToSpeech.ERROR) append("景兆","（先生，语音合成返回错误："+ttsDiag+"）"); } }
    volatile int cloudGen=0;
    void cloudSpeak(String clean){ final int my=++cloudGen; ensureVolume();
        new Thread(()->{ try{ for(String part:clean.split("(?<=[。！？；])")){ if(part.trim().isEmpty()||my!=cloudGen) continue;
            byte[] audio=fetchTts(part.trim()); if(audio==null||audio.length<100) throw new Exception("empty audio");
            File f=new File(getCacheDir(),"tts"+System.nanoTime()+".mp3"); FileOutputStream o=new FileOutputStream(f); o.write(audio); o.close();
            MediaPlayer mp=new MediaPlayer(); mp.setDataSource(f.getAbsolutePath()); mp.prepare();
            lastTtsMs=System.currentTimeMillis()-speakStart; mp.start();
            while(mp.isPlaying()&&my==cloudGen) Thread.sleep(120);
            mp.release(); f.delete(); } }
        catch(Exception e){ h.post(()->{ append("景兆","（先生，云语音没接通，我切回本机声音。）");
            sp.edit().putString("ttsBase","").apply(); speakQueue(clean,true); }); } }).start(); }
    byte[] fetchTts(String text)throws Exception{ String base=sp.getString("ttsBase","").replaceAll("/+$","");
        String key=sp.getString("ttsKey",""), model=sp.getString("ttsModel","speech-2.8-turbo"), voice=sp.getString("ttsVoice","");
        boolean minimax=base.contains("minimax");
        boolean fish=base.contains("fish.audio")||base.contains("fish.ai");
        String url=minimax?(base.endsWith("/t2a_v2")?base:base+"/t2a_v2")
            :fish?(base.endsWith("/v1/tts")?base:base.endsWith("/v1")?base+"/tts":base+"/v1/tts")
            :(base.endsWith("/audio/speech")?base:base+"/audio/speech");
        JSONObject body=new JSONObject();
        String fishModel="s3-pro-free";
        if(minimax){ String mmM=model.isEmpty()||model.equals("s3-pro-free")||model.equals("tts-1")?"speech-2.8-turbo":model;
            body.put("model",mmM); body.put("text",text); body.put("stream",false); body.put("output_format","hex");
            JSONObject vs=new JSONObject(); vs.put("voice_id",voice.isEmpty()?"male-qn-jingying":voice);
            vs.put("speed",0.95); vs.put("vol",1); vs.put("pitch",-1); body.put("voice_setting",vs);
            body.put("audio_setting",new JSONObject().put("sample_rate",32000).put("format","mp3")); }
        else if(fish){ fishModel=model.isEmpty()||model.startsWith("speech-")||model.equals("tts-1")?"s3-pro-free":model;
            body.put("text",text);
            if(!voice.isEmpty()&&!voice.equals("male-qn-jingying")&&!voice.equals("onyx")) body.put("reference_id",voice);
            body.put("format","mp3"); }
        else{ body.put("model",model.isEmpty()?"tts-1":model); body.put("input",text);
            body.put("voice",voice.isEmpty()?"onyx":voice); body.put("response_format","mp3"); }
        HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();
        c.setRequestMethod("POST"); c.setConnectTimeout(15000); c.setReadTimeout(60000); c.setDoOutput(true);
        c.setRequestProperty("Content-Type","application/json"); c.setRequestProperty("Authorization","Bearer "+key);
        if(fish) c.setRequestProperty("model",fishModel);
        c.getOutputStream().write(body.toString().getBytes("UTF-8"));
        InputStream in=c.getResponseCode()<400?c.getInputStream():c.getErrorStream();
        byte[] resp=readAll(in);
        if(minimax){ JSONObject j=new JSONObject(new String(resp,"UTF-8"));
            String hex=j.getJSONObject("data").optString("audio","");
            byte[] out=new byte[hex.length()/2];
            for(int i=0;i<out.length;i++) out[i]=(byte)Integer.parseInt(hex.substring(i*2,i*2+2),16);
            return out; }
        return resp; }
    void ensureVolume(){ try{ AudioManager am=(AudioManager)getSystemService(AUDIO_SERVICE);
        if(am.getStreamVolume(AudioManager.STREAM_MUSIC)==0)
            am.setStreamVolume(AudioManager.STREAM_MUSIC,Math.max(1,am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)/3),0);
        if(Build.VERSION.SDK_INT>=26){ AudioFocusRequest fr=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()).build();
            am.requestAudioFocus(fr); } }catch(Exception e){} }
    public void onInit(int st){ if(st!=TextToSpeech.SUCCESS){ ttsDiag="引擎初始化失败 "+st;
            append("景兆","先生，语音引擎没起来（"+ttsDiag+"）。去设置点试听看诊断，或装一个中文语音引擎。"); return; }
        int r=tts.setLanguage(Locale.SIMPLIFIED_CHINESE);
        if(r==TextToSpeech.LANG_MISSING_DATA||r==TextToSpeech.LANG_NOT_SUPPORTED) r=tts.setLanguage(Locale.CHINA);
        if(r==TextToSpeech.LANG_MISSING_DATA||r==TextToSpeech.LANG_NOT_SUPPORTED) r=tts.setLanguage(Locale.CHINESE);
        ttsDiag="引擎 "+tts.getDefaultEngine()+" 语言结果 "+r;
        if(r==TextToSpeech.LANG_MISSING_DATA||r==TextToSpeech.LANG_NOT_SUPPORTED){
            append("景兆","先生，这台手机的语音引擎缺中文语音包（"+ttsDiag+"），所以没声音。点设置里的试听，我带您去下载语音包。");
            ttsOk=false; return; }
        try{ tts.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()); }catch(Exception e){}
        tts.setPitch(Math.max(0.5f,Math.min(1.8f,sp.getFloat("pitch",0.9f))));
        tts.setSpeechRate(Math.max(0.5f,Math.min(1.8f,sp.getFloat("rate",0.95f))));
        ttsOk=true;
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener(){
            public void onStart(String id){ lastTtsMs=System.currentTimeMillis()-speakStart; h.post(()->tick0()); }
            public void onDone(String id){ if(ttsQueue>0) ttsQueue--; }
            public void onError(String id){ h.post(()->append("景兆","（先生，播报出错："+ttsDiag+"）")); }
            public void onError(String id,int code){ h.post(()->append("景兆","（先生，播报出错码 "+code+"："+ttsDiag+"）")); } });
        if(pendingSpeak!=null){ String p=pendingSpeak; pendingSpeak=null; speak(p); } }
    void listen(){ if(tts!=null)tts.stop(); listenStart=System.currentTimeMillis();
        if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=0){
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO},1); return; }
        if(!SpeechRecognizer.isRecognitionAvailable(this)){ recordFallback(); return; }
        coreState("listening"); wave.setVisibility(View.VISIBLE); setMicText("\uD83D\uDD34 聆听中…点停结束");
        if(sr!=null){ try{sr.destroy();}catch(Exception e){} }
        sr=SpeechRecognizer.createSpeechRecognizer(this);
        sr.setRecognitionListener(new RecognitionListener(){
            public void onResults(Bundle r){ lastAsrMs=System.currentTimeMillis()-listenStart; endListen();
                ArrayList<String> a=r.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if(a!=null&&!a.isEmpty()){ String t=hotfix(a.get(0));
                    if(wakeMode&&!continuous){ if(t.contains("景兆")){ String rest=t.replaceAll(".*景兆[，,]?","").trim();
                            if(rest.length()>=1) ask(rest); else reply("我在，先生。您说，我听着。"); }
                        else maybeContinue(); }
                    else ask(t); }
                else maybeContinue(); }
            public void onError(int e){ endListen();
                String msg; switch(e){case SpeechRecognizer.ERROR_NO_MATCH:msg="没听清";break;
                    case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:msg="没听到声音";break;
                    case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:msg="麦克风权限被拒，去系统设置开启";break;
                    case SpeechRecognizer.ERROR_NETWORK:case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:msg="识别服务网络不通";break;
                    case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:msg="识别器忙";break;
                    default:msg="识别出错码 "+e;}
                if(e==SpeechRecognizer.ERROR_CLIENT||e==SpeechRecognizer.ERROR_SERVER||e==SpeechRecognizer.ERROR_NETWORK){
                    append("景兆","先生，系统识别用不了（"+msg+"），我切到自录音。"); recordFallback(); }
                else{ Toast.makeText(MainActivity.this,msg+"，先生。再说一次。",Toast.LENGTH_SHORT).show(); maybeContinue(); } }
            public void onReadyForSpeech(Bundle p){}
            public void onBeginningOfSpeech(){}
            public void onRmsChanged(float v){ wave.push((v+2)/12f); }
            public void onBufferReceived(byte[] b){}
            public void onEndOfSpeech(){}
            public void onPartialResults(Bundle p){ ArrayList<String> a=p.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if(a!=null&&!a.isEmpty()) input.setText(a.get(0)); }
            public void onEvent(int t,Bundle p){}
        });
        Intent i=new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE,"zh-CN");
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS,true);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE,getPackageName());
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,1200);
        try{ sr.startListening(i); }catch(Exception e){ endListen(); recordFallback(); } }
    void setMicText(String t){ if(micBtn!=null) micBtn.setText(t); if(holoMicBtn!=null) holoMicBtn.setText(t); }
    void endListen(){ wave.setVisibility(View.INVISIBLE); setMicText("\uD83C\uDFA4 语音"); coreState("idle"); }
    public void onRequestPermissionsResult(int rc,String[] perms,int[] res){ super.onRequestPermissionsResult(rc,perms,res);
        if(rc==1) Voice.onMicPermissionResult(this,res); }
    protected void onResume(){ super.onResume(); Voice.onResumeCheck(this); startLightSensor(); }
    protected void onPause(){ Agent.stop(this); stopLightSensor(); super.onPause(); }
    volatile boolean recording=false;
    void recordFallback(){ String asrBase=sp.getString("asrBase","");
        if(asrBase.isEmpty()){
            hudShow(hud("语音识别")
            .setMessage("先生，这台手机没有可用的系统语音识别服务。\n\n两个办法：\n1. 用输入法自带语音：点输入框，键盘上点麦克风说话（立即可用）\n2. 在设置里填语音转写接口（OpenAI 兼容 /audio/transcriptions），之后点语音我自录音转写")
            .setPositiveButton("去设置", (d,w)->settings())
            .setNeutralButton("用输入法语音",(d,w)->{ input.requestFocus();
                ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE))
                .showSoftInput(input,0); })
            .setNegativeButton("知道了",null)); return; }
        if(recording){ recording=false; return; }
        recording=true; wave.setVisibility(View.VISIBLE); setMicText("\uD83D\uDD34 录音中…再点语音结束");
        coreState("listening");
        new Thread(()->{ try{
            int srHz=16000; int minBuf=AudioRecord.getMinBufferSize(srHz,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT);
            AudioRecord ar=new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,srHz,
                AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,Math.max(minBuf,8192));
            if(ar.getState()!=AudioRecord.STATE_INITIALIZED)
                ar=new AudioRecord(MediaRecorder.AudioSource.MIC,srHz,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,Math.max(minBuf,8192));
            ByteArrayOutputStream pcm=new ByteArrayOutputStream(); byte[] buf=new byte[2048];
            ar.startRecording(); long t0=System.currentTimeMillis(); long lastLoud=t0;
            while(recording&&System.currentTimeMillis()-t0<30000){ int n=ar.read(buf,0,buf.length);
                if(n>0){ pcm.write(buf,0,n); double sum=0;
                    for(int i=0;i+1<n;i+=2){ int v=(buf[i]&0xff)|((buf[i+1])<<8); sum+=(double)v*v; }
                    double rms=Math.sqrt(sum/Math.max(1,n/2))/32768.0;
                    final float lv=(float)Math.min(1,rms*6); h.post(()->wave.push(lv));
                    if(rms>0.012) lastLoud=System.currentTimeMillis();
                    if(System.currentTimeMillis()-t0>1500&&System.currentTimeMillis()-lastLoud>1200) break; } }
            ar.stop(); ar.release(); recording=false;
            h.post(()->{ wave.setVisibility(View.INVISIBLE); setMicText("\uD83C\uDFA4 语音"); coreState("thinking"); });
            byte[] wav=wavEncode(pcm.toByteArray(),srHz);
            String text=transcribe(wav);
            h.post(()->{ if(text!=null&&!text.trim().isEmpty()) ask(text.trim());
                else append("景兆","先生，转写没成功，检查设置里的转写接口，或用输入法语音。"); });
        }catch(Exception e){ recording=false; h.post(()->{ wave.setVisibility(View.INVISIBLE);
            append("景兆","先生，录音失败："+e.getMessage()); }); } }).start(); }
    byte[] wavEncode(byte[] pcm,int srHz)throws Exception{ ByteArrayOutputStream o=new ByteArrayOutputStream();
        o.write("RIFF".getBytes("ASCII")); writeIntLE(o,36+pcm.length); o.write("WAVEfmt ".getBytes("ASCII"));
        writeIntLE(o,16); writeShortLE(o,1); writeShortLE(o,1); writeIntLE(o,srHz); writeIntLE(o,srHz*2);
        writeShortLE(o,2); writeShortLE(o,16); o.write("data".getBytes("ASCII")); writeIntLE(o,pcm.length); o.write(pcm);
        return o.toByteArray(); }
    void writeIntLE(ByteArrayOutputStream o,int v){ o.write(v&0xff); o.write((v>>8)&0xff); o.write((v>>16)&0xff); o.write((v>>24)&0xff); }
    void writeShortLE(ByteArrayOutputStream o,int v){ o.write(v&0xff); o.write((v>>8)&0xff); }
    String transcribe(byte[] wav){ try{ String base=sp.getString("asrBase","").replaceAll("/+$","");
            String url=base.endsWith("/audio/transcriptions")?base:base+"/audio/transcriptions";
            String boundary="----hermes"+System.currentTimeMillis();
            HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();
            c.setRequestMethod("POST"); c.setConnectTimeout(15000); c.setReadTimeout(60000); c.setDoOutput(true);
            c.setRequestProperty("Content-Type","multipart/form-data; boundary="+boundary);
            String k=sp.getString("asrKey",""); if(!k.isEmpty()) c.setRequestProperty("Authorization","Bearer "+k);
            OutputStream out=c.getOutputStream();
            out.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\n"
                +sp.getString("asrModel","whisper-1")+"\r\n").getBytes("UTF-8"));
            out.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\"language\"\r\n\r\nzh\r\n").getBytes("UTF-8"));
            out.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\"file\"; filename=\"voice.wav\"\r\nContent-Type: audio/wav\r\n\r\n").getBytes("UTF-8"));
            out.write(wav); out.write(("\r\n--"+boundary+"--\r\n").getBytes("UTF-8")); out.close();
            InputStream in=c.getResponseCode()<400?c.getInputStream():c.getErrorStream();
            String resp=new String(readAll(in),"UTF-8");
            return new JSONObject(resp).optString("text",""); }catch(Exception e){ return null; } }
    // ===== 设置页组件（VIZOR 分组卡片 / 字段 / 开关行 / 动作行 / 滑块） =====
    LinearLayout vizorCard(String code, String title){
        LinearLayout box=new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(vizorCardBg()); box.setPadding(dp(14),dp(12),dp(14),dp(12));
        LinearLayout head=new LinearLayout(this); head.setOrientation(LinearLayout.HORIZONTAL); head.setGravity(Gravity.CENTER_VERTICAL);
        View bar=new View(this); GradientDrawable b=new GradientDrawable(); b.setColor(0xFFFF3B2A); b.setCornerRadius(dp(2));
        bar.setBackground(b); head.addView(bar,new LinearLayout.LayoutParams(dp(3),dp(15)));
        TextView h=tv(title,13.5f,HUD_TEXT); notoText(h,true,0.06f); h.setIncludeFontPadding(false);
        LinearLayout.LayoutParams hp=new LinearLayout.LayoutParams(0,-2,1); hp.leftMargin=dp(8); head.addView(h,hp);
        if(code!=null&&!code.isEmpty()){ TextView c=tv(code,8,0x99FF6A4D); hudLabel(c,0.24f); c.setIncludeFontPadding(false); head.addView(c); }
        box.addView(head,new LinearLayout.LayoutParams(-1,-2));
        return box;
    }
    void vizorSub(LinearLayout box, String text){
        TextView t=tv(text,11.5f,HUD_BRIGHT); notoText(t,true,0.04f); t.setIncludeFontPadding(false);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2); lp.topMargin=dp(14); box.addView(t,lp);
        View d=new View(this); d.setBackgroundColor(0x22FF6A4D);
        LinearLayout.LayoutParams dp2=new LinearLayout.LayoutParams(-1,Math.max(1,dp(1))); dp2.topMargin=dp(6); box.addView(d,dp2);
    }
    void vizorField(LinearLayout box, String label, EditText e, boolean secret){
        TextView l=tv(label,11,HUD_DIM); notoText(l,false,0.04f); l.setIncludeFontPadding(false);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2); lp.topMargin=dp(10); box.addView(l,lp);
        if(secret) e.setInputType(0x81);
        e.setTextColor(HUD_TEXT); e.setHintTextColor(HUD_HINT); e.setTextSize(14.5f); e.setIncludeFontPadding(false);
        e.setSingleLine(true); e.setMinHeight(dp(46)); e.setBackground(hudEditBg());
        e.setPadding(dp(12),dp(10),dp(12),dp(10));
        if(Build.VERSION.SDK_INT>=29) e.setTextCursorDrawable(new ColorDrawable(HUD_BRIGHT));
        LinearLayout.LayoutParams elp=new LinearLayout.LayoutParams(-1,-2); elp.topMargin=dp(5); box.addView(e,elp);
    }
    void vizorSwitchRow(LinearLayout box, String title, String sub, CheckBox cb){
        LinearLayout row=new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0,dp(8),0,dp(8));
        LinearLayout mid=new LinearLayout(this); mid.setOrientation(LinearLayout.VERTICAL);
        row.addView(mid,new LinearLayout.LayoutParams(0,-2,1));
        TextView t=tv(title,14.5f,HUD_TEXT); notoText(t,false,0.02f); t.setIncludeFontPadding(false); mid.addView(t);
        if(sub!=null&&!sub.isEmpty()){
            TextView s=tv(sub,10.5f,HUD_HINT); notoText(s,false,0.01f); s.setIncludeFontPadding(false);
            LinearLayout.LayoutParams sp=new LinearLayout.LayoutParams(-1,-2); sp.topMargin=dp(2); mid.addView(s,sp);
        }
        cb.setText(""); cb.setButtonTintList(android.content.res.ColorStateList.valueOf(HUD_BRIGHT));
        cb.setMinWidth(dp(48)); cb.setMinHeight(dp(48)); cb.setGravity(Gravity.CENTER);
        row.addView(cb,new LinearLayout.LayoutParams(dp(48),dp(48)));
        box.addView(row,new LinearLayout.LayoutParams(-1,-2));
    }
    void vizorActionRow(LinearLayout box, String title, String sub, View.OnClickListener click){
        LinearLayout row=new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(4),dp(10),dp(4),dp(10)); row.setMinimumHeight(dp(48));
        row.setBackground(vizorRowBg()); row.setClickable(true);
        LinearLayout mid=new LinearLayout(this); mid.setOrientation(LinearLayout.VERTICAL);
        row.addView(mid,new LinearLayout.LayoutParams(0,-2,1));
        TextView t=tv(title,14,HUD_SUB); notoText(t,false,0.02f); t.setIncludeFontPadding(false); mid.addView(t);
        if(sub!=null&&!sub.isEmpty()){
            TextView s=tv(sub,10.5f,HUD_HINT); notoText(s,false,0.01f); s.setIncludeFontPadding(false);
            LinearLayout.LayoutParams sp=new LinearLayout.LayoutParams(-1,-2); sp.topMargin=dp(2); mid.addView(s,sp);
        }
        TextView chev=tv("›",16,0x99FF6A4D); notoText(chev,false,0); chev.setIncludeFontPadding(false); row.addView(chev);
        row.setOnClickListener(click); pressFeedback(row);
        box.addView(row,new LinearLayout.LayoutParams(-1,-2));
    }
    void vizorSlider(LinearLayout box, String label, SeekBar sb){
        TextView l=tv(label,11,HUD_DIM); notoText(l,false,0.04f); l.setIncludeFontPadding(false);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2); lp.topMargin=dp(10); box.addView(l,lp);
        sb.setPadding(dp(2),dp(6),dp(2),dp(6));
        sb.setProgressTintList(android.content.res.ColorStateList.valueOf(HUD_CYAN));
        sb.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x33FF3B2A));
        sb.setThumbTintList(android.content.res.ColorStateList.valueOf(HUD_BRIGHT));
        box.addView(sb,new LinearLayout.LayoutParams(-1,dp(40)));
    }
    void vizorTip(LinearLayout box, String text){
        TextView t=tv(text,11.5f,HUD_DIM); notoText(t,false,0.01f); t.setLineSpacing(dp(2),1.35f);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2); lp.topMargin=dp(8); box.addView(t,lp);
    }
    LinearLayout vizorTextBody(String text){
        LinearLayout box=new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16),dp(12),dp(16),dp(12));
        TextView t=tv(text,15,HUD_SUB); notoText(t,false,0.015f); t.setLineSpacing(dp(3),1.34f);
        t.setTextIsSelectable(true); box.addView(t,new LinearLayout.LayoutParams(-1,-2));
        return box;
    }
    LinearLayout vizorFooterBtn(String label, boolean primary, View.OnClickListener click){
        LinearLayout f=new LinearLayout(this); f.setOrientation(LinearLayout.HORIZONTAL); f.setGravity(Gravity.CENTER_VERTICAL);
        f.setPadding(dp(14),dp(10),dp(14),dp(12));
        Button b=btn(label); if(primary) btnPrimary(b); b.setOnClickListener(click);
        f.addView(b,new LinearLayout.LayoutParams(-1,dp(48)));
        return f;
    }
    void addVizorCard(LinearLayout parent, View card){
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2); lp.topMargin=dp(12); parent.addView(card,lp);
    }
    void settings(){
        final Dialog[] dd=new Dialog[1];
        LinearLayout lay=new LinearLayout(this); lay.setOrientation(LinearLayout.VERTICAL);
        lay.setPadding(dp(12),dp(8),dp(12),dp(14)); lay.setBackgroundColor(0);

        // ---------- MODEL · 智能模型 ----------
        EditText base=new EditText(this); base.setHint("https://developer.amd.com.cn/radeon/api/v1");
        base.setText(sp.getString("base","https://developer.amd.com.cn/radeon/api/v1"));
        EditText key=new EditText(this); key.setHint("API key（只存本机）"); key.setText(sp.getString("key",""));
        EditText model=new EditText(this); model.setHint("模型名"); model.setText(sp.getString("model","DeepSeek-V4.1-Flash-1214"));
        LinearLayout modelCard=vizorCard("MODEL","智能模型");
        vizorField(modelCard,"API 地址",base,false);
        vizorField(modelCard,"API Key",key,true);
        vizorField(modelCard,"模型名",model,false);
        vizorActionRow(modelCard,"一键填 AMD DeepSeek","developer.amd.com.cn/radeon/api/v1 · DeepSeek-V4.1-Flash-1214",
            v->{ base.setText("https://developer.amd.com.cn/radeon/api/v1"); model.setText("DeepSeek-V4.1-Flash-1214"); });
        vizorActionRow(modelCard,"一键填 SenseNova","token.sensenova.cn/v1 · sensenova-6.9-flash",
            v->{ base.setText("https://token.sensenova.cn/v1"); model.setText("sensenova-6.9-flash"); });
        vizorActionRow(modelCard,"一键填 MiniMax 大模型","api.minimaxi.com/v1 · MiniMax-M2.7（对话/智能体，可改 M3/M2.5）",
            v->{ base.setText("https://api.minimaxi.com/v1"); model.setText("MiniMax-M2.7"); });
        vizorActionRow(modelCard,"API / 插件挂载说明","OpenAI 兼容接口与自建后端说明",v->apiInfo());
        vizorTip(modelCard,"Key 只存在手机本机，不上传。核心 UI 基于 VIZOR Hermes Suite（MIT）。");
        addVizorCard(lay,modelCard);

        // ---------- VOICE · 语音 ----------
        CheckBox offlineTts=new CheckBox(this); offlineTts.setChecked(sp.getBoolean("offlineTts",true));
        CheckBox freeTts=new CheckBox(this); freeTts.setChecked(sp.getBoolean("freeTts",true));
        EditText ttsBase=new EditText(this); ttsBase.setHint("https://api.fish.audio（或 api.minimaxi.com/v1）"); ttsBase.setText(sp.getString("ttsBase",""));
        EditText ttsKey=new EditText(this); ttsKey.setHint("云语音 key（只存本机）"); ttsKey.setText(sp.getString("ttsKey",""));
        EditText ttsModel=new EditText(this); ttsModel.setHint("s3-pro-free（Fish）/ speech-2.8-turbo（MiniMax）"); ttsModel.setText(sp.getString("ttsModel","s3-pro-free"));
        EditText ttsVoice=new EditText(this); ttsVoice.setHint("Fish 声音 ID（可留空）/ male-qn-jingying"); ttsVoice.setText(sp.getString("ttsVoice",""));
        EditText asrBase=new EditText(this); asrBase.setHint("https://api.openai.com/v1（可选）"); asrBase.setText(sp.getString("asrBase",""));
        EditText asrKey=new EditText(this); asrKey.setHint("转写接口 key（只存本机）"); asrKey.setText(sp.getString("asrKey",""));
        EditText asrModel=new EditText(this); asrModel.setHint("whisper-1"); asrModel.setText(sp.getString("asrModel","whisper-1"));
        SeekBar pitch=new SeekBar(this); pitch.setMax(100); pitch.setProgress((int)(sp.getFloat("pitch",0.9f)*50));
        SeekBar rate=new SeekBar(this); rate.setMax(100); rate.setProgress((int)(sp.getFloat("rate",0.95f)*50));
        LinearLayout voiceCard=vizorCard("VOICE","语音");
        vizorSwitchRow(voiceCard,"内置离线中文语音","默认发声，不用联网 / 不用语音包",offlineTts);
        vizorSwitchRow(voiceCard,"免费在线语音兜底","本机没中文包时自动出声，需可用的网络",freeTts);
        vizorActionRow(voiceCard,"试听声音","按当前音调和语速播报一句",v->{
            if(ttsOk){ tts.setPitch(pitch.getProgress()/50f); tts.setSpeechRate(rate.getProgress()/50f); }
            sp.edit().putBoolean("freeTts",freeTts.isChecked()).putBoolean("offlineTts",offlineTts.isChecked())
                .putFloat("rate",Math.max(0.5f,rate.getProgress()/50f)).apply();
            Tts.test(this); });
        vizorActionRow(voiceCard,"切换本机发音人","在系统中文音色之间循环试听",v->{
            try{ ArrayList<android.speech.tts.Voice> zh=new ArrayList<>();
                for(android.speech.tts.Voice vc:tts.getVoices()) if(vc.getLocale().getLanguage().equals("zh")) zh.add(vc);
                if(zh.isEmpty()){ Toast.makeText(this,"先生，没有中文发音人",Toast.LENGTH_SHORT).show(); return; }
                int idx=sp.getInt("voiceIdx",0)%zh.size();
                tts.setVoice(zh.get(idx)); sp.edit().putInt("voiceIdx",idx+1).putString("voiceName",zh.get(idx).getName()).apply();
                Toast.makeText(this,"发音人 "+(idx+1)+"/"+zh.size()+"："+zh.get(idx).getName(),Toast.LENGTH_SHORT).show();
                speak("先生，我在。这个声音您听着可还顺耳？"); }catch(Exception e){
                Toast.makeText(this,"先生，发音人切换失败",Toast.LENGTH_SHORT).show(); } });
        vizorSlider(voiceCard,"音调（默认 0.9）",pitch);
        vizorSlider(voiceCard,"语速（默认 0.95）",rate);
        vizorSub(voiceCard,"云音色 · Fish Audio 免费（自然度高）/ MiniMax（原项目同声，按量付费）");
        vizorActionRow(voiceCard,"一键填 Fish Audio（免费模型）","api.fish.audio · s3-pro-free · 去 fish.ai/app 注册领免费 Key（免信用卡）",
            v->{ ttsBase.setText("https://api.fish.audio"); ttsModel.setText("s3-pro-free"); });
        vizorActionRow(voiceCard,"一键填 MiniMax 语音合成（原项目同声）","api.minimaxi.com/v1 · speech-2.8-turbo · male-qn-jingying",
            v->{ ttsBase.setText("https://api.minimaxi.com/v1"); ttsModel.setText("speech-2.8-turbo"); });
        vizorField(voiceCard,"云语音地址",ttsBase,false);
        vizorField(voiceCard,"云语音 Key",ttsKey,true);
        vizorField(voiceCard,"云语音模型",ttsModel,false);
        vizorField(voiceCard,"云音色 voice_id",ttsVoice,false);
        vizorActionRow(voiceCard,"测试云语音连通性（不耗额度）","检查地址解析与连接；提示 DNS 污染/超时/被阻断",
            v->Tts.testCloud(this,ttsBase.getText().toString().trim()));
        vizorSub(voiceCard,"识别接口 · 可选云转写");
        vizorField(voiceCard,"语音转写接口",asrBase,false);
        vizorField(voiceCard,"转写接口 Key",asrKey,true);
        vizorField(voiceCard,"转写模型",asrModel,false);
        vizorActionRow(voiceCard,"重新检测语音识别","清除失败记录，下次点语音重试",
            v->{ Voice.resetDead(this); Toast.makeText(this,"先生，已清除识别失败记录，下次点语音重新检测",Toast.LENGTH_SHORT).show(); });
        vizorActionRow(voiceCard,"下载中文语音包 / 语音设置","跳转系统文字转语音设置",v->{
            try{ startActivity(new Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)); }catch(Exception e){ try{
            startActivity(new Intent("com.android.settings.TTS_SETTINGS")); }catch(Exception e2){
            Toast.makeText(this,"先生，去系统设置搜「文字转语音」下载中文包",Toast.LENGTH_LONG).show(); } } });
        vizorTip(voiceCard,"语音诊断："+Tts.diag(this)+"\n识别诊断："+Voice.diag(this));
        addVizorCard(lay,voiceCard);

        // ---------- BEHAVIOR · 主动与模式 ----------
        CheckBox proactive=new CheckBox(this); proactive.setChecked(sp.getBoolean("proactive",true));
        CheckBox local=new CheckBox(this); local.setChecked(sp.getBoolean("localMode",false));
        CheckBox power=new CheckBox(this); power.setChecked(sp.getBoolean("powerSave",false));
        LinearLayout behaviorCard=vizorCard("BEHAVIOR","主动与模式");
        vizorSwitchRow(behaviorCard,"主动关心","适时主动找先生对话，每天最多 3 次",proactive);
        vizorSwitchRow(behaviorCard,"本地兜底模式","不走 API，省电省流量，低配手机推荐",local);
        vizorSwitchRow(behaviorCard,"省电模式","暂停核心动画与高耗电特效",power);
        addVizorCard(lay,behaviorCard);

        // ---------- ABOUT · 关于与用量 ----------
        LinearLayout aboutCard=vizorCard("ABOUT","关于与用量");
        vizorTip(aboutCard,"用量统计：API 调用 "+sp.getLong("calls",0)+" 次，累计 "+sp.getLong("tokens",0)
            +" tokens（以接口返回 usage 为准，无返回记 0）");
        vizorTip(aboutCard,"景兆 HERMES 2.9.0 · VIZOR Optical Core · 离线中文语音/流式识别随包内置 · 云音色支持 Fish Audio 免费模型");
        addVizorCard(lay,aboutCard);

        // ---------- FOOTER ----------
        LinearLayout footer=new LinearLayout(this); footer.setOrientation(LinearLayout.HORIZONTAL); footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(dp(14),dp(10),dp(14),dp(12));
        Button cancel=btn("取消"); cancel.setOnClickListener(v->{ if(dd[0]!=null) dd[0].dismiss(); });
        Button save=btn("保存设置"); btnPrimary(save);
        save.setOnClickListener(v->{
            sp.edit().putString("base",base.getText().toString().trim())
                .putString("key",key.getText().toString().trim()).putString("model",model.getText().toString().trim())
                .putBoolean("localMode",local.isChecked()).putBoolean("powerSave",power.isChecked())
                .putFloat("pitch",Math.max(0.5f,pitch.getProgress()/50f)).putFloat("rate",Math.max(0.5f,rate.getProgress()/50f))
                .putString("asrBase",asrBase.getText().toString().trim()).putString("asrKey",asrKey.getText().toString().trim())
                .putString("asrModel",asrModel.getText().toString().trim()).putBoolean("proactive",proactive.isChecked())
                .putString("ttsBase",ttsBase.getText().toString().trim()).putString("ttsKey",ttsKey.getText().toString().trim())
                .putString("ttsModel",ttsModel.getText().toString().trim()).putString("ttsVoice",ttsVoice.getText().toString().trim())
                .putBoolean("freeTts",freeTts.isChecked()).putBoolean("offlineTts",offlineTts.isChecked()).apply();
            Tts.resetCloudBackoff(); OfflineTts.resetBroken(); // 新配置立即重试云，并给离线一次复探
            if(ttsOk){ tts.setPitch(pitch.getProgress()/50f); tts.setSpeechRate(rate.getProgress()/50f); }
            core.evaluateJavascript("setPaused("+(power.isChecked()?"true":"false")+")",null);
            append("景兆","设置记下了，先生。");
            if(dd[0]!=null) dd[0].dismiss();
        });
        LinearLayout.LayoutParams clp=new LinearLayout.LayoutParams(0,dp(48),1f); clp.rightMargin=dp(8);
        footer.addView(cancel,clp);
        footer.addView(save,new LinearLayout.LayoutParams(0,dp(48),1.2f));
        dd[0]=showVizorSheet("CONFIGURATION","设置",lay,footer,false);
    }
    void onboard(){
        final Dialog[] dd=new Dialog[1];
        LinearLayout f=new LinearLayout(this); f.setOrientation(LinearLayout.VERTICAL); f.setPadding(dp(14),dp(10),dp(14),dp(12));
        Button go=btn("去设置"); btnPrimary(go);
        go.setOnClickListener(v->{ sp.edit().putBoolean("onboarded",true).apply(); if(dd[0]!=null) dd[0].dismiss(); settings(); });
        Button localBtn=btn("本地模式先用");
        localBtn.setOnClickListener(v->{ sp.edit().putBoolean("onboarded",true).putBoolean("localMode",true).apply();
            append("景兆","好的先生，先本地陪您。想接模型时去设置填 key 即可。"); if(dd[0]!=null) dd[0].dismiss(); });
        Button know=btn("知道了");
        know.setOnClickListener(v->{ sp.edit().putBoolean("onboarded",true).apply(); if(dd[0]!=null) dd[0].dismiss(); });
        f.addView(go,new LinearLayout.LayoutParams(-1,dp(48)));
        LinearLayout.LayoutParams l2=new LinearLayout.LayoutParams(-1,dp(48)); l2.topMargin=dp(8); f.addView(localBtn,l2);
        LinearLayout.LayoutParams l3=new LinearLayout.LayoutParams(-1,dp(48)); l3.topMargin=dp(8); f.addView(know,l3);
        dd[0]=showVizorSheet("WELCOME","先生，欢迎使用景兆",vizorTextBody(
            "一键可用，三步：\n1. 点「去设置」选一键填 AMD DeepSeek 或 SenseNova\n2. 粘贴您的 API key 保存\n3. 回来打字或点语音说「嘿景兆」\n\n没有 key 也能用：选本地模式，管家本地陪聊、记偏好、控设备。"),f,true);
    }
    void guide(){
        final Dialog[] dd=new Dialog[1];
        dd[0]=showVizorSheet("FIELD MANUAL","景兆使用指南",vizorTextBody("【使用指南】\n· 说话：打字发送，或点语音说「嘿景兆」\n· 记忆：说「我喜欢…/记住…/提醒我…」自动记下\n· 设备指令：打开手电筒/关手电筒、打开微信/QQ/抖音/相机/设置、音量大一点/小一点、还剩多少电\n· 全息：点顶部「全息」横屏全屏核心，适合全息棱镜/投屏，再点任意处退出\n\n【部署指导】\n· 手机版：设置填 OpenAI 兼容 API 地址+key+模型即可，无需服务器\n· 低配手机：开本地兜底+省电模式\n· 自建后端：把 API 地址指向自己的 OpenAI 兼容服务（/v1/chat/completions），景兆即成开源壳\n· 声音：设置里调音调语速并试听\n· 行程：说「明天去学校然后去图书馆」生成任务卡\n· 推荐：先说「我常喝拿铁」，再说「附近推荐喝什么」，说「换一个」换单\n· 提醒：说「30分钟后提醒我喝水」\n· 文档：说「生成文档：周末计划」\n· 任务：点顶部「任务」或说「任务：扫描一下手机」\n\n【娱乐与增强】\n· 娱乐：暂停音乐/下一首/讲个笑话/猜数字/成语接龙/生成壁纸\n· 智能增强：帮我规划周末学习/我的文件/搜一下 xxx/新闻简报\n\n【全App内】\n· 地图导航：说「导航去南昌西站」App内真实地图，搜索/路线/定位跟随/转向播报\n· 功能卡片：菜单第一项，新闻/搜索等全在App内卡片打开\n· 语音：识别语言自动切换，不再报码12；没中文语音包自动在线出声\n【2.0】\n· 声音：内置离线中文男声模型随包打包，默认发声，不用联网不用语音包（设置可关）\n· 地图：红色粒子3D地图，拖动旋转双指缩放，搜索导航都在App内\n· 核心：拖动旋转、双指缩放、双击复位\n· 全息：右上角退出按钮/返回键/顶部下滑退出，左上角显示状态"),
            vizorFooterBtn("知道了",true,v->{ if(dd[0]!=null) dd[0].dismiss(); }),true);
    }
    void apiInfo(){
        final Dialog[] dd=new Dialog[1];
        dd[0]=showVizorSheet("API / PLUGIN","API / 插件挂载",vizorTextBody("景兆是开源壳：所有智能来自您挂载的 API。\n\n挂载方式：设置里填任意 OpenAI 兼容接口\nPOST {地址}/chat/completions\nHeader: Authorization: Bearer <key>\nBody: {model, messages:[system管家人格+记忆+历史]}\n\n插件思路：在您的后端做工具层（查天气/日程/智能家居），把后端地址填进来，景兆负责 HUD、语音、记忆与人格，后端负责能力扩展。本地设备指令不走 API，手机直接执行。\n\n注意：MiniMax 有两条不同产品线——\n· 文本大模型（MiniMax-M2.7 / M3 等，POST /v1/chat/completions）：对话与智能体，填在「智能模型」；\n· 语音合成 Speech（speech-2.8-turbo，POST /v1/t2a_v2）：只把回复念出来，填在「语音 · 云音色」。\n同账号的 API Key 两条线通用。"),
            vizorFooterBtn("知道了",true,v->{ if(dd[0]!=null) dd[0].dismiss(); }),true);
    }
    void toggleHolo(){ holo=!holo;
        if(holo){ setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
            menuBtn.setVisibility(View.GONE); bottomPanel.setVisibility(View.GONE);
            if(hudTop!=null) hudTop.setVisibility(View.GONE);
            if(vMarkView!=null) vMarkView.setVisibility(View.GONE);
            holoExit.setVisibility(View.VISIBLE); holoStatus.setVisibility(View.VISIBLE);
            if(holoBar!=null){ holoBar.setVisibility(View.VISIBLE); holoBar.bringToFront(); }
            updateHoloStatus();
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            speak("全息模式，先生。底部可语音、输入、菜单；右上角或返回键退出。"); }
        else{ setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            menuBtn.setVisibility(View.VISIBLE); bottomPanel.setVisibility(View.VISIBLE); applyLayout();
            if(hudTop!=null) hudTop.setVisibility(View.VISIBLE);
            if(vMarkView!=null) vMarkView.setVisibility(View.VISIBLE);
            holoExit.setVisibility(View.GONE); holoStatus.setVisibility(View.GONE);
            if(holoBar!=null) holoBar.setVisibility(View.GONE);
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN); } }
    void holoInput(){
        final Dialog[] dd=new Dialog[1];
        EditText e=new EditText(this); e.setSingleLine(true);
        LinearLayout box=new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14),dp(10),dp(14),dp(10));
        vizorField(box,"全息模式 · 对景兆说",e,false);
        LinearLayout bar=new LinearLayout(this); bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL); bar.setPadding(dp(14),dp(10),dp(14),dp(12));
        Button cancel=btn("取消"); cancel.setOnClickListener(v->{ if(dd[0]!=null) dd[0].dismiss(); });
        Button send=btn("发送"); btnPrimary(send);
        send.setOnClickListener(v->{ String str=e.getText().toString().trim(); if(str.isEmpty()) return;
            if(dd[0]!=null) dd[0].dismiss(); interruptAll(); ask(str); });
        LinearLayout.LayoutParams clp=new LinearLayout.LayoutParams(0,dp(48),1f); clp.rightMargin=dp(8);
        bar.addView(cancel,clp);
        bar.addView(send,new LinearLayout.LayoutParams(0,dp(48),1.2f));
        dd[0]=showVizorSheet("HOLO INPUT","全息 · 输入",box,bar,true);
        e.postDelayed(()->{ try{ e.requestFocus();
            android.view.inputmethod.InputMethodManager im=(android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);
            if(im!=null) im.showSoftInput(e,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT); }catch(Exception ignored){} },220);
    }
    void updateHoloStatus(){ if(holoStatus==null) return;
        java.text.SimpleDateFormat f=new java.text.SimpleDateFormat("M月d日 EEEE HH:mm",java.util.Locale.CHINA);
        Intent bi=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        int lvl=bi!=null?bi.getIntExtra(BatteryManager.EXTRA_LEVEL,-1):-1;
        long days=(System.currentTimeMillis()-sp.getLong("first",System.currentTimeMillis()))/86400000+1;
        holoStatus.setText("景兆 HERMES · 全息\n"+f.format(new java.util.Date())+" · MOOD "+emotion
            +"\n陪伴第"+days+"天 · 记忆 "+history().length()+" 条 · 电量 "+lvl+"%"
            +"\n声音："+(sp.getBoolean("offlineTts",true)?"内置离线":"旧通道")
            +"\n拖动旋转 · 双指缩放 · 双击复位");
        holoStatus.append("\n底部：语音 / 输入 / 菜单 · 右上「退出全息」或返回键"); }
    public void onBackPressed(){ if(holo){ toggleHolo(); return; } super.onBackPressed(); }
    // 核心触摸: 只转核心内部相机(拖动惯性在 core 内), 绝不旋转/缩放 WebView 平面(那会倾斜成梯形)
    // 双指捏合 -> 核心相机距离; 双击 -> 弹簧复位+触感; 全息顶部下滑退出; 其余触摸原样交给核心
    // 核心触摸全部归 WebView/JS。原生只观察、永不消费(return false),
    // 完整触摸流含 ACTION_POINTER_DOWN/双指 MOVE 原样放行, JS 自己做捏合缩放与双击 resetView+impulse。
    // 原生不再转发 zoomDelta(scaleDet 已停用, 否则与 JS 捏合双重缩放), 也不再转发双击 resetView。
    // 原生仅保留: DOWN 时禁止父容器拦截、全息顶部下滑退出侦测、第二指落下轻触感。
    void setupCoreTouch(){
        final float[] downX=new float[1],downY=new float[1]; final boolean[] holoExitArmed=new boolean[1];
        final Runnable[] radialPending=new Runnable[1];
        core.setOnTouchListener((v,e)->{
            switch(e.getActionMasked()){
                case android.view.MotionEvent.ACTION_DOWN:
                    if(v.getParent()!=null) v.getParent().requestDisallowInterceptTouchEvent(true);
                    downX[0]=e.getX(); downY[0]=e.getY(); holoExitArmed[0]=holo&&e.getY()<dp(80);
                    h.removeCallbacks(radialPending[0]);
                    radialPending[0]=()->{ if(!holo&&radialView!=null&&radialView.getParent()==null)
                        showRadial(downX[0],downY[0]); };
                    /* 核心 JS 长按充能约 0.4-0.8s，900ms 后唤出径向轮盘，两者不打架 */
                    if(!holo) h.postDelayed(radialPending[0],900);
                    break;
                case android.view.MotionEvent.ACTION_POINTER_DOWN:
                    h.removeCallbacks(radialPending[0]);
                    haptic(core,HapticFeedbackConstants.CLOCK_TICK); break;
                case android.view.MotionEvent.ACTION_MOVE:
                    if(e.getPointerCount()>1||Math.hypot(e.getX()-downX[0],e.getY()-downY[0])>dp(14))
                        h.removeCallbacks(radialPending[0]);
                    if(e.getPointerCount()==1&&holoExitArmed[0]&&e.getY()-downY[0]>dp(160)){
                        holoExitArmed[0]=false;
                        haptic(core,HapticFeedbackConstants.LONG_PRESS); toggleHolo(); }
                    break;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    h.removeCallbacks(radialPending[0]); holoExitArmed[0]=false; break;
            }
            return false; });
    }
    String deviceCmd(String s){ try{
        if(s.contains("手电筒")||s.contains("闪光灯")){ boolean on=!s.contains("关");
            CameraManager cm=(CameraManager)getSystemService(CAMERA_SERVICE);
            for(String id:cm.getCameraIdList()){ Boolean f=cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if(f!=null&&f){ cm.setTorchMode(id,on); torchOn=on; return on?"手电筒打开了，先生。":"手电筒关了，先生。"; } }
            return "先生，这台手机没找到闪光灯。"; }
        if(s.contains("音量")){ AudioManager am=(AudioManager)getSystemService(AUDIO_SERVICE);
            int dir=(s.contains("小")||s.contains("低"))?AudioManager.ADJUST_LOWER:AudioManager.ADJUST_RAISE;
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC,dir,AudioManager.FLAG_SHOW_UI); return "音量调好了，先生。"; }
        if(s.contains("多少电")||s.contains("电量")){ Intent bi=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            int lvl=bi!=null?bi.getIntExtra(BatteryManager.EXTRA_LEVEL,-1):-1;
            return "先生，手机电量还剩 "+lvl+"%。"; }
        String[][] apps={{"微信","com.tencent.mm"},{"QQ","com.tencent.mobileqq"},{"抖音","com.ss.android.ugc.aweme"},
            {"哔哩","tv.danmaku.bili"},{"B站","tv.danmaku.bili"},{"支付宝","com.eg.android.AlipayGphone"},
            {"淘宝","com.taobao.taobao"},{"网易云","com.netease.cloudmusic"},{"相机",""},{"设置",""}};
        if(s.contains("打开")||s.contains("启动")){ for(String[] a:apps) if(s.contains(a[0])){
            if(a[0].equals("相机")){ startActivity(new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE)); return "相机打开了，先生。"; }
            if(a[0].equals("设置")){ startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS)); return "设置打开了，先生。"; }
            Intent i=getPackageManager().getLaunchIntentForPackage(a[1]);
            if(i!=null){ startActivity(i); return a[0]+"打开了，先生。"; }
            return "先生，手机里没装"+a[0]+"，或它不让外部启动。"; } }
        }catch(Exception e){ return "先生，这个指令我没执行成功："+e.getMessage(); }
        return null; }

    // ===== 1.3: 开机自检/遥测 =====
    void bootBrief(){ try{ ActivityManager am=(ActivityManager)getSystemService(ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mi=new ActivityManager.MemoryInfo(); am.getMemoryInfo(mi);
        String host=sp.getString("base",""); try{host=new URL(host).getHost();}catch(Exception e){}
        boolean asr=SpeechRecognizer.isRecognitionAvailable(this);
        String brief="开机自检完成，先生。\n节点："+(host.isEmpty()?"未配置":host)+"（"+sp.getString("model","")+"）\n通道："+(sp.getBoolean("localMode",false)||sp.getString("key","").isEmpty()?"本地":"API")+"\n记忆："+history().length()+" 条，偏好 "+(prefsText().isEmpty()?0:prefsText().split("\n").length)+" 项\n遥测：CPU "+Runtime.getRuntime().availableProcessors()+" 核，内存可用 "+(mi.availMem/1048576)+"/"+(mi.totalMem/1048576)+" MB\nvoice "+(asr?"✓":"✗")+" · tools ✓ · memory ✓";
        append("景兆 · 简报",brief); }catch(Exception e){ append("景兆","自检完成，先生。"); } }
    // ===== 1.3: 行程规划 =====
    boolean isTrip(String s){ return (s.contains("去")||s.contains("出行")||s.contains("行程")||s.contains("路线"))&&(s.contains("然后")||s.contains("再去")||s.contains("怎么去")||s.contains("安排")||s.contains("行程")||s.contains("路线")); }
    void tripDialog(){ EditText e=hudEdit("如：明天去学校然后去图书馆再回家");
        hudShow(hud("意图 → 行程").setView(hudWrap(e))
            .setPositiveButton("规划",(d,w)->{String s=e.getText().toString().trim(); if(!s.isEmpty()){append("先生",s); tripPlan(s);}})
            .setNegativeButton("取消",null)); }
    void tripPlan(String s){ String body=s.replaceAll("^(明天|今天|后天|帮我|安排一下|规划一下)+","")
            .replace("怎么去","").replace("行程","").replace("路线","");
        String[] parts=body.split("然后|再去|接着|，|,|、|和");
        ArrayList<String> stops=new ArrayList<>();
        for(String p:parts){ String t=p.trim().replaceAll("^去","").replaceAll("^(我要|我想|出发)","").trim();
            if(t.length()>=1&&t.length()<=20) stops.add(t); }
        if(stops.isEmpty()) stops.add("目的地");
        int legs=stops.size(); int distKm=legs*2; int walkMin=distKm*12; int steps=distKm*1300;
        StringBuilder sb=new StringBuilder("行程任务卡，先生（简化估算，未接实时地图）：\n");
        sb.append("出发 → "); for(String st:stops) sb.append(st).append(" → "); sb.append("完成\n");
        sb.append("共 ").append(legs).append(" 站，估算约 ").append(distKm).append(" 公里，步行约 ")
          .append(walkMin).append(" 分钟 / ").append(steps).append(" 步（按每站约2公里估）。\n");
        for(int i=0;i<stops.size();i++) sb.append(i+1).append(". ").append(stops.get(i)).append("（预留30分钟）\n");
        sb.append("需要我按这个设提醒吗？说「30分钟后提醒我出发」即可。");
        reply(sb.toString()); showRoute(stops); }
    class RouteView extends View{ ArrayList<String> stops; Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        RouteView(Context c,ArrayList<String> st){super(c);stops=st;setMinimumHeight(dp(300));}
        protected void onDraw(Canvas cv){ super.onDraw(cv); cv.drawColor(HUD_PANEL);
            int n=stops.size()+1; float w=getWidth(),hgt=getHeight();
            p.setColor(0xFFFF3B2A); p.setStrokeWidth(4);
            float px=60,py=hgt-60;
            for(int i=0;i<n;i++){ float x=60+(w-120)*i/Math.max(1,n-1); float y=hgt-60-(hgt-140)*(i%2==0?0.15f:0.75f)*(i==0?0:1);
                if(i>0) cv.drawLine(px,py,x,y,p);
                p.setStyle(Paint.Style.FILL); cv.drawCircle(x,y,16,p);
                p.setColor(HUD_TEXT); p.setTextSize(30); p.setFakeBoldText(true); p.setTextAlign(Paint.Align.CENTER);
                cv.drawText(i==0?"出发":stops.get(i-1),x,y-30,p); p.setColor(0xFFFF3B2A); px=x;py=y; } } }
    void showRoute(ArrayList<String> stops){ RouteView rv=new RouteView(this,stops);
        hudShow(hud("路线（简化地图）").setView(rv).setPositiveButton("知道了",null),0.94f,-2); }
    // ===== 1.3: 记忆驱动推荐 =====
    void recommend(boolean change){ if(change) recIndex++;
        String drink=sp.getString("drinkPref",""), food=sp.getString("foodPref","");
        String[] drinks={"拿铁（少冰）","美式","桂花拿铁","燕麦拿铁","柠檬茶"};
        String[] foods={"牛肉粉","盖浇饭","轻食沙拉","馄饨","拌粉"};
        String main=!drink.isEmpty()?drink:(!food.isEmpty()?food:"拿铁");
        String[] pool=!food.isEmpty()&&drink.isEmpty()?foods:drinks;
        String alt=pool[Math.abs(recIndex)%pool.length];
        String pick=change?alt:main;
        reply("先生，按您常"+(drink.isEmpty()?"吃":"喝")+"的习惯，附近推荐卡：\n首选："+pick+"\n备选："+alt+" / "+pool[(Math.abs(recIndex)+1)%pool.length]
            +"\n（未接实时商家数据，按偏好生成品类；说「换一个」我给您换单。下单需您在外卖App确认，我不假装已下单。）"); }
    // ===== 1.3: 任务入口 =====
    void taskDialog(){ LinearLayout lay=new LinearLayout(this); lay.setOrientation(LinearLayout.VERTICAL); lay.setPadding(dp(20),dp(8),dp(20),dp(4));
        EditText e=hudEdit("给景兆一个任务，如：扫描一下手机状态"); lay.addView(e);
        String[] ops={"重构","部署","扫描","通用"};
        for(String op:ops){ Button b=btn(op); b.setOnClickListener(v->{String s=e.getText().toString().trim();
            runTask("任务["+op+"]："+(s.isEmpty()?op+"方案":s));});
            LinearLayout.LayoutParams blp=new LinearLayout.LayoutParams(-1,-2); blp.topMargin=dp(8); b.setLayoutParams(blp); lay.addView(b); }
        hudShow(hud("任务入口").setView(lay).setNegativeButton("取消",null)); }
    void runTask(String s){ append("先生",s);
        String tasks=sp.getString("tasks",""); sp.edit().putString("tasks",tasks+"\n"+new SimpleDateFormat("MM-dd HH:mm",Locale.CHINA).format(new Date())+" "+s).apply();
        if(s.contains("扫描")){ ActivityManager am=(ActivityManager)getSystemService(ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi=new ActivityManager.MemoryInfo(); am.getMemoryInfo(mi);
            Intent bi=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            int lvl=bi!=null?bi.getIntExtra(BatteryManager.EXTRA_LEVEL,-1):-1;
            reply("扫描完成，先生。电量 "+lvl+"%，内存可用 "+(mi.availMem/1048576)+" MB，记忆 "+history().length()
                +" 条，API 累计 "+sp.getLong("tokens",0)+" tokens。状态正常。"); return; }
        new Thread(()->{ String r=callApi("请把这个任务拆成可执行方案，条理清楚，注明哪些需要先生确认："+s);
            h.post(()->reply(r)); }).start(); }
    // ===== 1.3: 提醒 =====
    boolean handleReminder(String s){ if(!s.contains("提醒")) return false;
        Matcher m=Pattern.compile("(\\d+)\\s*(分钟|小时)后提醒我(.+)").matcher(s);
        if(m.find()){ long mins=Integer.parseInt(m.group(1))*(m.group(2).equals("小时")?60:1);
            setReminder(mins,m.group(3).trim()); return true; }
        Matcher m2=Pattern.compile("明天\\s*(\\d{1,2})[:点](\\d{0,2})?提醒我(.+)").matcher(s);
        if(m2.find()){ Calendar c=Calendar.getInstance(); c.add(Calendar.DAY_OF_YEAR,1);
            c.set(Calendar.HOUR_OF_DAY,Integer.parseInt(m2.group(1)));
            c.set(Calendar.MINUTE,m2.group(2)==null||m2.group(2).isEmpty()?0:Integer.parseInt(m2.group(2)));
            c.set(Calendar.SECOND,0);
            long mins=(c.getTimeInMillis()-System.currentTimeMillis())/60000;
            setReminder(Math.max(1,mins),m2.group(3).trim()); return true; }
        reply("先生，告诉我时间即可，如「30分钟后提醒我喝水」或「明天8点提醒我带伞」。"); return true; }
    void setReminder(long mins,String text){ try{ AlarmManager am=(AlarmManager)getSystemService(ALARM_SERVICE);
        Intent i=new Intent(this,ReminderReceiver.class); i.putExtra("text",text);
        PendingIntent pi=PendingIntent.getBroadcast(this,(int)(System.currentTimeMillis()%100000),i,
            PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        long at=System.currentTimeMillis()+mins*60000;
        try{ JSONArray ra; try{ra=new JSONArray(sp.getString("reminders","[]"));}catch(Exception e2){ra=new JSONArray();}
            ra.put(new JSONObject().put("at",at).put("text",text));
            sp.edit().putString("reminders",ra.toString()).apply(); }catch(Exception e2){}
        try{ if(Build.VERSION.SDK_INT>=23) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,pi);
            else am.set(AlarmManager.RTC_WAKEUP,at,pi); }
        catch(SecurityException se){ am.set(AlarmManager.RTC_WAKEUP,at,pi); }
        reply("记下了，先生。"+mins+" 分钟后提醒您："+text+"。到时我发通知。");
        }catch(Exception e){ reply("先生，提醒没设上："+e.getMessage()); } }
    // ===== 1.3: 文档生成 =====
    void docDialog(){ EditText e=hudEdit("文档主题，如：周末计划");
        hudShow(hud("生成文档").setView(hudWrap(e))
            .setPositiveButton("生成",(d,w)->genDoc(e.getText().toString().trim()))
            .setNegativeButton("取消",null)); }
    void genDoc(String topic){ if(topic.isEmpty()) topic="未命名文档"; append("先生","生成文档："+topic);
        final String tp=topic;
        new Thread(()->{ String content=callApi("请生成一份简体中文文档，主题："+tp+"。结构清晰，有标题和条目。");
            try{ File dir=getExternalFilesDir(null); if(dir==null) dir=getFilesDir();
                File f=new File(dir,tp.replaceAll("[\\\\/:*?\"<>|]","_")+".md");
                FileOutputStream o=new FileOutputStream(f);
                o.write(("# "+tp+"\n\n"+content+"\n").getBytes("UTF-8")); o.close();
                h.post(()->{ reply("文档生成好了，先生："+f.getName()+"。就在景兆里看。");
                    Cards.show(this,"文档："+tp,content); });
            }catch(Exception e){ h.post(()->reply("先生，文档保存失败："+e.getMessage()+"\n"+content)); } }).start(); }

    protected void onDestroy(){ h.removeCallbacks(navWatch); stopLightSensor();
        if(navFx!=null&&rootView!=null) rootView.removeView(navFx);
        if(tts!=null)tts.shutdown(); super.onDestroy(); }

    // ================= Lane5: 环境光适配(强光/暗光) =================
    // 光线传感器 1s 节流+平滑+迟滞, 只在模式切换时动窗口; 无传感器则保持正常模式
    void startLightSensor(){ try{
        if(sensorMgr==null) sensorMgr=(android.hardware.SensorManager)getSystemService(SENSOR_SERVICE);
        if(sensorMgr!=null&&lightSensor==null) lightSensor=sensorMgr.getDefaultSensor(android.hardware.Sensor.TYPE_LIGHT);
        if(sensorMgr!=null&&lightSensor!=null) sensorMgr.registerListener(luxListener,lightSensor,1000000);
        }catch(Exception ignored){} }
    void stopLightSensor(){ try{ if(sensorMgr!=null) sensorMgr.unregisterListener(luxListener); }catch(Exception ignored){} }
    void onLux(float lux){ long nowMs=System.currentTimeMillis(); if(nowMs-lastLuxAt<900) return; lastLuxAt=nowMs;
        luxSmooth=luxSmooth<0?lux:luxSmooth*0.65f+lux*0.35f;
        int mode=lightMode;
        if(lightMode==1){ if(luxSmooth<1400) mode=luxSmooth<8?2:0; }        // 强光退出迟滞
        else if(lightMode==2){ if(luxSmooth>22) mode=luxSmooth>2600?1:0; }  // 暗光退出迟滞
        else{ if(luxSmooth>2600) mode=1; else if(luxSmooth<8) mode=2; }     // 户外/强窗光 >2600, 夜间 <8
        if(mode!=lightMode) applyLightMode(mode); }
    GradientDrawable bottomBg(boolean bright){ GradientDrawable bg=grad(bright?0xFF2E0A06:0xE62A0706,
            bright?0xFF1A0404:0xE6120202,14);
        bg.setStroke(Math.max(1,dp(bright?2:1)),bright?0xCCFF6A4D:0x55FF3B2A); return bg; }
    void applyLightMode(int mode){ lightMode=mode; boolean bright=mode==1,dark=mode==2;
        try{ WindowManager.LayoutParams lp=getWindow().getAttributes();
            // 强光: 本窗口亮度地板(省电时封顶0.78); 其余交还系统自动亮度,不跟用户抢
            lp.screenBrightness=bright?((appPowerSave()||systemPowerSave())?0.78f:0.92f):-1f;
            getWindow().setAttributes(lp); }catch(Exception ignored){}
        if(dimOverlay!=null) dimOverlay.animate().alpha(dark?0.20f:0f)
            .setDuration(reducedMotion()?0:450).start(); // 暗光整屏压一层,不改系统亮度
        if(bottomPanel!=null) bottomPanel.setBackground(bottomBg(bright)); // 强光底栏全不透明+粗描边
        if(status!=null){ status.setTextColor(bright?0xFFFFEFE8:HUD_DIM); status.setTextSize(bright?11.5f:10.5f); }
        if(chat!=null) chat.setTextColor(bright?HUD_TEXT:HUD_SUB);
        if(input!=null) input.setHintTextColor(bright?0xFFFFC9B8:HUD_HINT);
        // 强光: 半透明玻璃按钮会被环境光吃掉, 关键键改实心红底
        if(menuBtn!=null) menuBtn.setBackground(chipBg(bright));
        if(micBtn!=null) micBtn.setBackground(chipBg(bright));
        if(stopBtn!=null) stopBtn.setBackground(chipBg(bright));
        corePost("{type:'vizor-silk',gain:"+(bright?"2.75":dark?"1.45":"2.05")+"}"); } // 核心辉光同步

    // ================= Lane5: 核心 <-> 导航 粒子转场 =================
    // 打开: 莫比乌斯环粒子拆分消散 -> 重组成地图粒子(道路网+路线), 约850ms 后真正打开导航
    // 返回: pollNavReturn 侦测 Nav 对话框关闭, 反向重组成环。省电/减动效: 直接打开,不播动画
    void openNavTransition(Runnable action){ openNavTransition(action,true); }
    void openNavTransition(final Runnable action,boolean toMap){
        if(action==null||navFxRunning) return; // 转场中连点不重复打开(误触防护)
        if(reducedMotion()||rootView==null){ action.run(); return; }
        navFxRunning=true;
        if(toMap) corePost("{type:'vizor-silk',morph:4,impulse:1}"); // 核心先散开,与覆盖层拆环同拍
        startNavFx(true,()->{ navFxRunning=false;
            if(!isFinishing()&&!isDestroyed()) action.run(); }); }
    void startNavFx(boolean forward,Runnable done){
        if(rootView==null){ if(done!=null) done.run(); return; }
        if(navFx!=null) rootView.removeView(navFx);
        navFx=new ParticleTransitionView(this,forward);
        navFx.setElevation(dp(40)); navFx.setClickable(true); // 转场中吞掉触摸,防穿透误触
        rootView.addView(navFx,new FrameLayout.LayoutParams(-1,-1));
        final ParticleTransitionView fx=navFx;
        android.animation.ValueAnimator va=android.animation.ValueAnimator.ofFloat(0f,1f);
        va.setDuration(850); va.setInterpolator(new android.view.animation.LinearInterpolator());
        va.addUpdateListener(a->{ fx.progress=(Float)a.getAnimatedValue(); fx.invalidate(); });
        // 保险丝: 动画回调万一丢失, 1.4s 后强制摘除全屏转场层, 绝不长期拦截核心/地图触摸
        h.postDelayed(()->{ if(navFx==fx){ rootView.removeView(fx); navFx=null; } },1400);
        va.addListener(new android.animation.AnimatorListenerAdapter(){
            boolean fired=false;
            public void onAnimationEnd(android.animation.Animator a){ finish(); }
            public void onAnimationCancel(android.animation.Animator a){ finish(); }
            void finish(){ if(fired) return; fired=true;
                if(navFx==fx){ rootView.removeView(fx); navFx=null; }
                if(done!=null) done.run(); } });
        va.start(); }
    void pollNavReturn(){ boolean open=false;
        try{ open=Nav.dlg!=null&&Nav.dlg.isShowing(); }catch(Exception ignored){}
        if(open){ navWasOpen=true; return; }
        if(navWasOpen){ navWasOpen=false;
            if(!reducedMotion()&&!navFxRunning&&rootView!=null){ navFxRunning=true;
                corePost("{type:'vizor-silk',morph:0}"); // 核心重组成莫比乌斯环
                startNavFx(false,()->navFxRunning=false); }
            else corePost("{type:'vizor-silk',state:'idle'}"); } }
    // 粒子转场视图: 200 粒子预计算(环/散/地图三组坐标), onDraw 零分配, 只画圆+少量引导线
    class ParticleTransitionView extends View{
        final boolean forward; float progress=0f;
        static final int NP=200;
        final float[] ringX=new float[NP],ringY=new float[NP],midX=new float[NP],midY=new float[NP];
        final float[] mapX=new float[NP],mapY=new float[NP],delay=new float[NP],psz=new float[NP];
        final boolean[] route=new boolean[NP];
        final Paint pp=new Paint(Paint.ANTI_ALIAS_FLAG); final RectF oval=new RectF();
        ParticleTransitionView(Context c,boolean fwd){ super(c); forward=fwd; build(); }
        float clamp01(float v){ return v<0?0:v>1?1:v; }
        void build(){ java.util.Random r=new java.util.Random(20261225L);
            boolean land=getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE;
            float cx=land?0.34f:0.5f, cy=land?0.44f:0.36f, rx=land?0.24f:0.37f, ry=land?0.30f:0.19f;
            float[] roadsY={0.16f,0.32f,0.50f,0.68f,0.85f}, roadsX={0.14f,0.32f,0.50f,0.68f,0.86f};
            float[][] rt={{0.16f,0.84f},{0.34f,0.63f},{0.47f,0.67f},{0.63f,0.43f},{0.81f,0.23f}};
            for(int i=0;i<NP;i++){
                double th=i*2*Math.PI/NP+(r.nextFloat()-0.5f)*0.05;
                float band=(float)Math.sin(th/2)*0.045f*(i%3-1); // 莫比乌斯扭转的带宽感
                ringX[i]=cx+(float)Math.cos(th)*(rx+band);
                ringY[i]=cy+(float)Math.sin(th)*(ry+band*0.6f);
                float out=0.16f+r.nextFloat()*0.30f, swirl=(r.nextFloat()-0.5f)*0.5f;
                midX[i]=clamp01(ringX[i]+(float)Math.cos(th+swirl)*out+(r.nextFloat()-0.5f)*0.10f);
                midY[i]=clamp01(ringY[i]+(float)Math.sin(th+swirl)*out*0.8f+(r.nextFloat()-0.5f)*0.10f);
                float kind=r.nextFloat();
                if(kind<0.20f){ route[i]=true; // 路线粒子: 沿折线均匀取点
                    float u=r.nextFloat()*(rt.length-1); int seg=Math.min(rt.length-2,(int)u); float fu=u-seg;
                    mapX[i]=rt[seg][0]+(rt[seg+1][0]-rt[seg][0])*fu+(r.nextFloat()-0.5f)*0.012f;
                    mapY[i]=rt[seg][1]+(rt[seg+1][1]-rt[seg][1])*fu+(r.nextFloat()-0.5f)*0.012f;
                }else if(kind<0.72f){ mapX[i]=0.06f+r.nextFloat()*0.88f;
                    mapY[i]=roadsY[r.nextInt(roadsY.length)]+(r.nextFloat()-0.5f)*0.016f;
                }else{ mapX[i]=roadsX[r.nextInt(roadsX.length)]+(r.nextFloat()-0.5f)*0.016f;
                    mapY[i]=0.08f+r.nextFloat()*0.84f; }
                delay[i]=r.nextFloat(); psz[i]=route[i]?2.6f:1.4f+r.nextFloat()*1.6f;
            } }
        protected void onDraw(Canvas cv){ super.onDraw(cv);
            float w=getWidth(),hgt=getHeight(),p=clamp01(progress);
            boolean land=w>hgt; float cx=(land?0.34f:0.5f)*w, cy=(land?0.44f:0.36f)*hgt;
            float rx=(land?0.24f:0.37f)*w, ry=(land?0.30f:0.19f)*hgt;
            float bgA=forward?(p*p*(3-2*p))*0.96f:(1-p*p*(3-2*p))*0.96f;
            pp.setStyle(Paint.Style.FILL); pp.setColor(0xFF070202); pp.setAlpha((int)(bgA*255));
            cv.drawRect(0,0,w,hgt,pp);
            // 引导线: 环椭圆 与 地图道路网, 随进度此消彼长
            float ringGuide=forward?clamp01(1-p*2.2f):clamp01((p-0.45f)*2.2f);
            float mapGuide=forward?clamp01((p-0.45f)*2.2f):clamp01(1-p*2.2f);
            pp.setStyle(Paint.Style.STROKE); pp.setStrokeWidth(Math.max(1f,dp(1)));
            if(ringGuide>0.01f){ pp.setColor(0xFFFF3B2A); pp.setAlpha((int)(ringGuide*90));
                oval.set(cx-rx,cy-ry,cx+rx,cy+ry); cv.drawOval(oval,pp);
                oval.set(cx-rx*0.86f,cy-ry*0.86f,cx+rx*0.86f,cy+ry*0.86f); cv.drawOval(oval,pp); }
            if(mapGuide>0.01f){ pp.setColor(0xFFFF3B2A); pp.setAlpha((int)(mapGuide*55));
                float[] gy={0.16f,0.32f,0.50f,0.68f,0.85f}, gx={0.14f,0.32f,0.50f,0.68f,0.86f};
                for(float v:gy) cv.drawLine(w*0.06f,hgt*v,w*0.94f,hgt*v,pp);
                for(float v:gx) cv.drawLine(w*v,hgt*0.08f,w*v,hgt*0.92f,pp); }
            pp.setStyle(Paint.Style.FILL);
            float dens=getResources().getDisplayMetrics().density;
            for(int i=0;i<NP;i++){
                float q=clamp01((p-delay[i]*0.18f)/0.82f);
                float sx=forward?ringX[i]:mapX[i], sy=forward?ringY[i]:mapY[i];
                float ex=forward?mapX[i]:ringX[i], ey=forward?mapY[i]:ringY[i];
                float x,y,alpha;
                if(q<0.45f){ float t=q/0.45f; t=1-(1-t)*(1-t); // 拆分消散: 先快后慢外扩
                    x=sx+(midX[i]-sx)*t; y=sy+(midY[i]-sy)*t; alpha=1f-0.45f*t;
                }else{ float t=(q-0.45f)/0.55f; t=t*t*(3-2*t); // 重组: 平滑落位
                    x=midX[i]+(ex-midX[i])*t; y=midY[i]+(ey-midY[i])*t; alpha=0.55f+0.45f*t; }
                pp.setColor(route[i]?0xFFFF8A5C:(i%5==0?0xFFFF6A4D:0xFFFF3B2A));
                pp.setAlpha((int)(clamp01(alpha)*235));
                cv.drawCircle(x*w,y*hgt,psz[i]*dens*0.75f,pp);
            } }
    }
}
