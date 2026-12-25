package com.zhaofan.hermes;
import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.*;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.lang.ref.WeakReference;
import java.util.*;

// ===== 景兆 1.9 Lane2 · App 内听歌音乐小卡片 =====
// 全部在 App 内播放，不跳网易云/QQ音乐：
//  1) 本地音乐：MediaStore.Audio 查询手机歌曲，点选播放（运行时权限 code 42）
//  2) 免费在线源：SomaFM 免费电台流 https://ice1.somafm.com/{channel}-128-mp3
//     （groovesalad 已验证可达；其余为 SomaFM 公开频道 id，播放失败会如实报错并可切台）
//  3) 选歌推荐 pickAndPlay：搜本地歌名命中直接播；没命中不假装有版权曲库，
//     按时段/情绪选电台频道（或本地随机一首）在卡片里直接播放。
// 播放状态：静态 MediaPlayer 单例，关卡片不停止，menu/open 可重开卡片控制。
// TTS 冲突：请求 AUDIOFOCUS_GAIN，TTS 的 TRANSIENT_MAY_DUCK 会触发本播放器 duck；
//           本模块自己的播报再加一层手动 duck 并按字数估时恢复；焦点 duck 在 TTS
//           停说后由轮询恢复（MainActivity.ensureVolume 不 abandon 焦点，故需此兜底）。
// 人类生活审计（嘈杂/单手/走路/吃饭）：
//  - 耳机拔出/蓝牙断开（ACTION_AUDIO_BECOMING_NOISY）自动暂停，绝不突然外放；
//  - 来电/导航占焦点：通话中不硬播（延迟焦点，挂断自动续），外部导航 duck
//    不会被自家 TTS 的恢复轮询误顶回去；手动暂停/停止后焦点回来不复活；
//  - 先生说话时 Voice 调 duckForVoice 让音乐让路，停听后自动恢复；
//  - 起播/续播/音量大跳变都淡入，耳机里不炸耳朵；系统音量为 0 时明说不硬抬；
//  - 卡片按钮单手化：播放键最大居中，来源按钮 2x2 等宽，进度/音量条加高热区。
// Manifest 需加（本文件不改 Manifest，由主工程统一加）：
//   <uses-permission android:name="android.permission.READ_MEDIA_AUDIO"/>
//   <uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE" android:maxSdkVersion="32"/>
//   INTERNET 已有。WAKE_LOCK / 前台服务为可选（息屏保活/通知栏控制），未加也能播，
//   但进程被系统回收后播放会停——这是无前台服务方案的已知限制。
public class Music {
    // ---------- 静态播放状态（单例，关卡片不停止） ----------
    static MediaPlayer mp=null;
    static final int SRC_NONE=0, SRC_LOCAL=1, SRC_RADIO=2;
    static int src=SRC_NONE;
    static String curTitle="", curArtist="", curUri=""; // 本地=content uri，电台=流地址
    static boolean prepared=false, wantPlay=false, buffering=false, radioPaused=false;
    static long startedAt=0;              // 电台直播已播时长起点（本地不用）
    static int volPct=-1;                 // 播放器音量 0-100，-1=未从 sp 载入
    static boolean shuffle=false;
    static int consecErr=0;
    static WeakReference<MainActivity> lastA=new WeakReference<>(null);

    static class Song{ String title,artist,album,uri; long durMs; }
    static ArrayList<Song> localList=null; static long localListAt=0; static int localIdx=-1;
    static int radioIdx=-1;
    static int builtinIdx=-1; // 正在放内置音乐时在 BUILTIN 里的下标，-1=不是内置

    // SomaFM 频道：id / 显示名 / 风格说明 / 情绪·时段关键词（供选台打分）
    static final String[][] RADIO={
        {"groovesalad","Groove Salad","轻缓电子 · 氛围律动","专注 下午 上午 平静 轻柔 安静 工作"},
        {"lush","Lush","梦幻人声 · 柔和氛围","低落 夜里 傍晚 安静 轻柔 治愈 放松"},
        {"dronezone","Drone Zone","深空 drone · 极慢氛围","深夜 疲惫 睡眠 助眠 安静 放松 焦虑"},
        {"deepspaceone","Deep Space One","深空氛围 · 星际感","深夜 太空 安静 睡眠"},
        {"spacestation","Space Station Soma","太空氛围电子","太空 夜里 专注"},
        {"missioncontrol","Mission Control","太空任务音频 · 氛围","太空 好奇 夜里"},
        {"sonicuniverse","Sonic Universe","现代爵士","爵士 上午 清晨 专注"},
        {"secretagent","Secret Agent","间谍爵士 · lounge","爵士 傍晚 夜里 怀旧"},
        {"fluid","Fluid","器乐嘻哈 · 律动氛围","开心 活力 上午 下午 律动"},
        {"beatblender","Beat Blender","深夜 house · 舞曲律动","开心 夜里 活力 舞曲"},
        {"cliqhop","cliqhop idm","IDM 电子 · 节奏感","专注 工作 电子 下午"},
        {"vaporwaves","Vaporwaves","蒸汽波 · 复古氛围","傍晚 怀旧 夜里 复古"},
        {"poptron","PopTron","独立流行 · 合成器","开心 流行 下午 活力"},
    };
    static String radioUrl(int i){ return "https://ice1.somafm.com/"+RADIO[i][0]+"-128-mp3"; }

    // ---------- 固定接口 ----------
    public static boolean handle(MainActivity a,String s){
        if(a==null||s==null) return false;
        String t=s.trim(); if(t.isEmpty()) return false;
        lastA=new WeakReference<>(a);
        try{
            boolean ours = src!=SRC_NONE && mp!=null;
            // 停止 / 暂停：只在确有本模块播放时抢占，避免抢 TTS 与 Lane3 的媒体键控制
            if(t.contains("关掉音乐")||t.contains("关闭音乐")||t.contains("把音乐停")||t.contains("停掉音乐")
                    ||t.equals("别放了")||t.equals("不要放了")||t.contains("停止播放")){
                if(ours){ stopPlayback(a); a.reply("音乐停了，先生。想听时说「听歌」我再放。"); return true; }
                if(t.contains("停止播放")) return false; // 没放我们这路，交给 Lane3/TTS
                a.reply("先生，我这边没在放音乐。说「听歌」我为您放一首。"); return true; }
            if(t.contains("暂停音乐")||t.contains("音乐暂停")||t.contains("暂停播放")||t.equals("暂停")){
                if(ours){ if(isPlaying()||wantPlay){ pausePlayback(a); a.reply("已暂停，先生。说「继续播放」接着听。"); }
                    else a.reply("已经暂停着了，先生。说「继续播放」接着听。"); return true; }
                if(t.equals("暂停")||t.contains("暂停播放")) return false; // 交给 Lane3/TTS
                a.reply("先生，我这边没在放音乐。要我放一首吗？说「听歌」就好。"); return true; }
            if(t.contains("继续播放")||t.contains("恢复播放")||t.contains("接着放")||t.contains("继续放")){
                if(ours&&!isPlaying()&&wantPlay){ a.reply("正在缓冲，先生：《"+curTitle+"》，马上就出声。"); return true; }
                if(ours&&!isPlaying()){ resumePlayback(a); a.reply("接着放，先生：《"+curTitle+"》。"); return true; }
                if(ours) { a.reply("正放着呢，先生：《"+curTitle+"》。"); return true; }
                return false; } // 没在放我们这路，交给 Lane3 媒体键
            if(t.contains("下一首")||t.contains("切歌")||t.contains("换首歌")||t.contains("换一首")||t.contains("换个频道")||t.contains("换台")){
                if(ours){ step(a,1,true); return true; } return false; }
            if(t.contains("上一首")||t.contains("上一个频道")){
                if(ours){ step(a,-1,true); return true; } return false; }
            if(t.contains("随机播放")){
                shuffle=!t.contains("关")&&!t.contains("顺序");
                if(t.contains("顺序")) shuffle=false;
                a.reply(shuffle?"随机播放已开，先生，本地歌曲会随机切。":"已切回顺序播放，先生。");
                refreshCard(a); return true; }
            if(t.contains("顺序播放")){ shuffle=false; a.reply("已切回顺序播放，先生。"); refreshCard(a); return true; }
            // 现在放的什么
            if((t.contains("现在放")||t.contains("正在放")||t.contains("这是什么歌")||t.contains("放的什么"))
                    &&ours){
                a.reply("先生，现在放的是《"+curTitle+"》"+(curArtist.isEmpty()?"":" — "+curArtist)
                    +(src==SRC_RADIO?"，SomaFM 电台直播。":"，您手机里的本地歌曲。")); return true; }
            // 打开卡片
            if(t.contains("音乐卡片")||t.contains("播放器")||t.equals("打开音乐")||t.equals("音乐")){
                open(a); return true; }
            // 电台
            if(t.contains("电台")){
                int ch=channelIn(t);
                if(ch>=0){ playRadio(a,ch,true); announce(a,"先生，为您切到 SomaFM "+RADIO[ch][1]+"，"+RADIO[ch][2]+"，直播中。"); return true; }
                if(t.contains("列表")||t.contains("有哪些")||t.contains("选")||t.contains("频道")){
                    radioList(a); return true; }
                pickAndPlay(a,"电台"); return true; }
            // 本地歌曲
            if(t.contains("本地歌")||t.contains("本地音乐")||t.contains("手机里的歌")||t.contains("我的歌")||t.equals("歌单")){
                localListDialog(a); return true; }
            // 音乐音量（纯「音量大一点」留给 Lane3 调系统媒体音量，同样作用于本播放器）
            if(t.contains("音乐音量")||t.contains("歌声音")){
                int d=(t.contains("大")||t.contains("高")||t.contains("加"))?15:(t.contains("小")||t.contains("低")||t.contains("减"))?-15:0;
                java.util.regex.Matcher m=java.util.regex.Pattern.compile("(\\d{1,3})").matcher(t);
                if(m.find()) setVol(a,Integer.parseInt(m.group(1)));
                else if(d!=0) setVol(a,vol(a)+d);
                a.reply("音乐音量百分之"+vol(a)+"，先生。"); refreshCard(a); return true; }
            // 听歌 / 选歌 / 播放X（「播放视频/播放量」这类不是听歌，别抢）
            boolean notMusic=t.contains("视频")||t.contains("播放量")||t.contains("直播");
            if(!notMusic&&(t.contains("选歌")||t.contains("听歌")||t.contains("放首歌")||t.contains("放一首")||t.contains("来首")
                    ||t.contains("来点音乐")||t.contains("放音乐")||t.contains("播放音乐")||t.contains("推荐一首")
                    ||t.contains("我想听")||t.startsWith("播放")||t.startsWith("放一下")||t.startsWith("听一下"))){
                pickAndPlay(a,extractQuery(t)); return true; }
        }catch(Exception e){ a.append("景兆","（先生，音乐这一下没处理好："+OfflineAsr.humanErr(e)+"。再说一次试试。）"); return true; }
        return false;
    }

    public static void open(MainActivity a){
        if(a==null) return; lastA=new WeakReference<>(a);
        if(card!=null&&card.dlg!=null&&card.dlg.isShowing()&&card.act==a){ refreshCard(a); return; }
        if(card!=null&&card.dlg!=null){ try{card.dlg.dismiss();}catch(Exception e){} }
        if(src==SRC_NONE) restoreLast(a);
        showCard(a);
    }

    public static void menu(MainActivity a){
        if(a==null) return; lastA=new WeakReference<>(a);
        if(src==SRC_NONE) restoreLast(a);
        String now = src==SRC_NONE ? "未播放" : ("《"+curTitle+"》"+(isPlaying()?" · 播放中":wantPlay?" · 缓冲中":" · 已暂停"));
        String[] items={"打开播放卡片（"+now+"）","为我选歌（按时段和情绪）","本地歌曲","SomaFM 电台频道",
            isPlaying()?"暂停":"播放 / 继续","上一首","下一首",
            "内置音乐库（离线）","随机播放："+(shuffle?"开":"关"),"停止播放"};
        a.hudShow(a.hud("音乐 · 先生请选").setAdapter(a.hudAdapter(items),(d,w)->{
            switch(w){
                case 0: open(a); break;
                case 1: pickAndPlay(a,""); break;
                case 2: localListDialog(a); break;
                case 3: radioList(a); break;
                case 4: if(src==SRC_NONE) pickAndPlay(a,"");
                        else if(isPlaying()){ pausePlayback(a); a.append("景兆","已暂停，先生。"); }
                        else { resumePlayback(a); a.append("景兆","接着放，先生：《"+curTitle+"》。"); } break;
                case 5: if(src!=SRC_NONE) step(a,-1,true); else a.append("景兆","先生，还没开始放。先选一首吧。"); break;
                case 6: if(src!=SRC_NONE) step(a,1,true); else a.append("景兆","先生，还没开始放。先选一首吧。"); break;
                case 7: builtinList(a); break;
                case 8: shuffle=!shuffle; a.append("景兆",shuffle?"随机播放已开，先生。":"顺序播放，先生。"); menu(a); break;
                case 9: stopPlayback(a); a.append("景兆","音乐停了，先生。"); break;
            } }));
    }

    // 选歌推荐：query 为空/泛指 -> 按时段+情绪选；query 是具体歌名 -> 先搜本地，命中直接播，
    // 没命中如实说明没有版权曲库，改放氛围相近的电台；query 是风格/情绪词 -> 直接选电台。
    public static void pickAndPlay(MainActivity a,String query){
        if(a==null) return; lastA=new WeakReference<>(a);
        String q=query==null?"":query.trim();
        int hour=Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        // 明确点名电台频道
        int ch=channelIn(q);
        if(ch>=0){ playRadio(a,ch,true);
            announce(a,"先生，为您放 SomaFM "+RADIO[ch][1]+"，"+RADIO[ch][2]+"，直播中。"); return; }
        boolean generic = q.isEmpty()||q.equals("歌")||q.equals("音乐")||q.equals("一首歌")||q.equals("首歌")
            ||q.contains("随便")||q.contains("推荐")||q.contains("选歌")||q.contains("听歌")||q.equals("电台")
            ||(q.contains("音乐")&&q.length()<=6);
        boolean style = !generic && isStyleQuery(q);
        if(!generic&&!style){
            // 具体歌名：搜本地
            if(!hasAudioPerm(a)){
                int c=pickChannel(a,q);
                playRadio(a,c,true);
                announce(a,"先生，您还没给我读音乐的权限，我查不了手机里的《"+q+"》，也没有版权曲库。"
                    +"先为您放 SomaFM "+RADIO[c][1]+"（"+RADIO[c][2]+"）。想听本地的，点卡片「本地歌曲」授权即可。");
                return; }
            a.append("景兆","先生，我在您手机里找找《"+q+"》…");
            searchLocal(a,q,hit->{
                if(hit!=null){
                    ensureLocalList(a,false,()->{
                        int idx=indexOfUri(hit.uri); localIdx=idx;
                        playSong(a,hit,true);
                        announce(a,"先生，找到本地的《"+hit.title+"》"
                            +(hit.artist.isEmpty()?"":" — "+hit.artist)+"，正在播放。"); });
                }else{
                    int c=pickChannel(a,q);
                    playRadio(a,c,true);
                    announce(a,"先生，您手机里没找到《"+q+"》，我也没有版权曲库，不假装能播。"
                        +"先为您放氛围相近的 SomaFM "+RADIO[c][1]+"（"+RADIO[c][2]+"），直播中。");
                } });
            return; }
        // 泛指/风格：按时段+情绪选。白天且本地有歌时，有时放本地随机一首。
        boolean night = hour>=23||hour<6;
        if(!style&&!night&&!q.equals("电台")&&hasAudioPerm(a)&&!"疲惫".equals(a.emotion)&&!"低落".equals(a.emotion)
                &&new Random().nextBoolean()){
            ensureLocalList(a,false,()->{
                if(localList!=null&&localList.size()>=3){
                    int idx=new Random().nextInt(localList.size()); localIdx=idx;
                    Song s=localList.get(idx); playSong(a,s,true);
                    announce(a,"先生，"+partOfDay(hour)+"给您从手机里挑了《"+s.title+"》"
                        +(s.artist.isEmpty()?"":" — "+s.artist)+"，正在播放。不喜欢说「下一首」。"); }
                else radioPickAnnounce(a,q,hour); });
            return; }
        radioPickAnnounce(a,q,hour);
    }
    static void radioPickAnnounce(MainActivity a,String q,int hour){
        int c=pickChannel(a,q);
        if(hour>=23||hour<6) setVol(a,Math.min(vol(a),60)); // 深夜放轻些
        playRadio(a,c,true);
        String emo=a.emotion==null?"平静":a.emotion;
        String care=(hour>=23||hour<6)?"夜深了，音量我放轻了。听一会儿就休息吧，我守着。"
            :"疲惫".equals(emo)?"您累了，这台放轻一点，闭眼歇会儿。"
            :"低落".equals(emo)?"我陪您听一会儿，慢慢来。"
            :"焦虑".equals(emo)?"先听一会儿，缓一缓。"
            :"";
        announce(a,"先生，"+partOfDay(hour)+"，您这会儿"+emo+"，给您放 SomaFM "
            +RADIO[c][1]+"，"+RADIO[c][2]+"，直播中。"+care
            +"想换说「下一首」，想听手机里的歌说「本地歌曲」。");
    }
    static String partOfDay(int h){ return h<5?"深夜":h<8?"清晨":h<11?"上午":h<14?"中午":h<17?"下午":h<19?"傍晚":h<23?"夜里":"深夜"; }
    static boolean isStyleQuery(String q){
        String[] ks={"安静","轻柔","爵士","电子","睡","专注","活力","怀旧","太空","氛围","治愈","放松","律动","舞曲","流行","复古","深夜","助眠"};
        for(String k:ks) if(q.contains(k)) return true; return false; }
    static String extractQuery(String t){
        String q=t.replaceAll("^(我想听|我想放|请播放|播放一下|播放|放一首|放首|来一首|来首|来点|放点|听一下|听听|放一下|放|选歌|听歌)","")
                  .replaceAll("(吧|的歌|这首歌|一首歌)$","").trim();
        if(q.equals("歌")||q.equals("音乐")||q.equals("一首")||q.equals("首")) return "";
        return q; }
    static int channelIn(String t){
        if(t==null) return -1; String low=t.toLowerCase(Locale.ROOT);
        for(int i=0;i<RADIO.length;i++){
            if(low.contains(RADIO[i][0])||low.contains(RADIO[i][1].toLowerCase(Locale.ROOT))) return i; }
        if(t.contains("深空")) return 3;
        if(t.contains("蒸汽波")) return 11;
        return -1; }
    // 按情绪+时段+query 关键词给频道打分，取前三随机，避免每次同一台
    static int pickChannel(MainActivity a,String q){
        int hour=Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        String emo=a.emotion==null?"平静":a.emotion;
        int[] score=new int[RADIO.length];
        for(int i=0;i<RADIO.length;i++){
            String keys=RADIO[i][3]+" "+RADIO[i][2];
            if(keys.contains(emo)) score[i]+=3;
            if(q!=null) for(String k:q.split("")) if(k.length()==1&&keys.contains(k)) score[i]+=1;
            if((hour>=23||hour<6)&&keys.contains("深夜")) score[i]+=4;
            if(hour>=5&&hour<11&&(keys.contains("清晨")||keys.contains("上午"))) score[i]+=2;
            if(hour>=11&&hour<18&&keys.contains("下午")) score[i]+=2;
            if(hour>=18&&hour<23&&(keys.contains("傍晚")||keys.contains("夜里"))) score[i]+=2;
            if(i==radioIdx) score[i]-=2; // 换台时尽量不重样
        }
        Integer[] order=new Integer[RADIO.length];
        for(int i=0;i<order.length;i++) order[i]=i;
        Arrays.sort(order,(x,y)->score[y]-score[x]);
        int top=Math.min(3,order.length);
        return order[new Random().nextInt(top)]; }

    // ---------- 播放核心 ----------
    static MediaPlayer player(MainActivity a){
        if(mp!=null) return mp;
        mp=new MediaPlayer();
        try{ mp.setAudioAttributes(new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()); }catch(Exception e){}
        mp.setOnPreparedListener(p->{ prepared=true; buffering=false; consecErr=0;
            // 通话/导航占着焦点时只缓冲不出声：wantPlay 是意图，focusBlocked 是闸门，
            // 焦点回来（挂断）由 GAIN 回调续播。缓冲中来电也不会在通话里突然出声。
            if(wantPlay&&!focusBlocked&&!pausedByNoisy){
                try{p.start();}catch(Exception e){} startedAt=System.currentTimeMillis();
                MainActivity act=lastA.get(); if(act!=null) startFade(act); }
            MainActivity act=lastA.get(); if(act!=null) refreshCard(act); });
        mp.setOnCompletionListener(p->{ MainActivity act=lastA.get(); if(act==null) return;
            if(src==SRC_LOCAL) step(act,1,false);           // 本地自动下一首
            else if(src==SRC_RADIO){ wantPlay=false; act.append("景兆","先生，电台流断了。说「听电台」我重新接上。"); refreshCard(act); } });
        mp.setOnErrorListener((p,what,extra)->{ MainActivity act=lastA.get();
            prepared=false; buffering=false;
            if(act!=null){
                if(consecErr<1&&src!=SRC_NONE){ consecErr++;
                    act.append("景兆","先生，这一路没播出来，我自动切下一路试试。");
                    step(act,1,false); }
                else{ wantPlay=false;
                    act.append("景兆","先生，播放没成功。"
                        +(src==SRC_RADIO?"多半是网络不通或这个频道暂时不可用，换个频道或稍后再试。说「听电台」我重新接。"
                                        :"这首文件可能已损坏或被移动了，换一首试试。")
                        +"（错误码 "+what+"/"+extra+"）");
                    refreshCard(act); } }
            return true; });
        mp.setOnInfoListener((p,what,extra)->{ if(what==MediaPlayer.MEDIA_INFO_BUFFERING_START) buffering=true;
            else if(what==MediaPlayer.MEDIA_INFO_BUFFERING_END) buffering=false;
            MainActivity act=lastA.get(); if(act!=null) refreshCard(act); return false; });
        mp.setOnBufferingUpdateListener((p,pct)->{ if(card!=null&&card.seek!=null&&src==SRC_RADIO)
            card.seek.setSecondaryProgress(pct*10); });
        return mp; }
    static boolean isPlaying(){ try{ return mp!=null&&prepared&&mp.isPlaying(); }catch(Exception e){ return false; } }
    static void startSource(MainActivity a,String uri,String title,String artist,int source,boolean openCard){
        lastA=new WeakReference<>(a);
        src=source; curUri=uri; curTitle=title; curArtist=artist==null?"":artist;
        prepared=false; buffering=true; wantPlay=true; radioPaused=false;
        // 明确起播 = 新意图：清掉耳机断开/语音让路的旧状态，别被上次场景卡住
        pausedByNoisy=false; voiceDuckFactor=1f; voiceDuckGen++;
        registerNoisy(a); // 耳机拔出自动暂停，从起播起就守着
        boolean granted=requestFocus(a);
        focusBlocked=!granted; pausedByFocus=!granted; // 通话中点播放：排队，挂断自动续
        if(!granted) toast(a,"先生，正在通话，音乐先排队，挂断后自动接着放。");
        hintIfSystemMuted(a);
        duckWhileSpeaking(a); // 导航/播报正念着时起播，先压低别盖住人声
        MediaPlayer p=player(a);
        try{ p.reset();
            if(source==SRC_LOCAL) p.setDataSource(a,Uri.parse(uri));
            else p.setDataSource(uri);
            applyVolume(a);
            p.prepareAsync();
        }catch(Exception e){ buffering=false; wantPlay=false;
            a.append("景兆","先生，这一路打开失败（"+OfflineAsr.humanErr(e)+"）。"
                +(source==SRC_RADIO?"检查一下网络，或换个频道。":"这首文件可能被移动了，换一首试试。")); }
        saveLast(a);
        if(openCard) open(a); else refreshCard(a); }
    static final String[][] BUILTIN={{"nebula.wav","星云 Nebula","景兆内置 · 生成式氛围"},{"rain.wav","雨夜 Rain","景兆内置 · 生成式氛围"},{"dawn.wav","晨光 Dawn","景兆内置 · 生成式氛围"}};
    static void builtinList(MainActivity a){
        String[] items=new String[BUILTIN.length];
        for(int i=0;i<BUILTIN.length;i++) items[i]="《"+BUILTIN[i][1]+"》离线内置";
        a.hudShow(a.hud("内置音乐库").setAdapter(a.hudAdapter(items),(d,w)->playBuiltin(a,w,true))); }
    static void playBuiltin(MainActivity a,int idx,boolean announceIt){
        new Thread(()->{ try{
            java.io.File dir=new java.io.File(a.getFilesDir(),"music"); dir.mkdirs();
            java.io.File f=new java.io.File(dir,BUILTIN[idx][0]);
            if(!f.isFile()||f.length()<10000){
                try(java.io.InputStream in=a.getAssets().open("music/"+BUILTIN[idx][0]);
                    java.io.FileOutputStream out=new java.io.FileOutputStream(f)){
                    byte[] buf=new byte[65536]; int n; while((n=in.read(buf))>0) out.write(buf,0,n); } }
            a.h.post(()->{ radioIdx=-1; builtinIdx=idx;
                startSource(a,android.net.Uri.fromFile(f).toString(),BUILTIN[idx][1],BUILTIN[idx][2],SRC_LOCAL,announceIt);
                if(announceIt) announce(a,"先生，为您放内置《"+BUILTIN[idx][1]+"》，离线播放。");
                else refreshCard(a); });
        }catch(Exception e){ a.h.post(()->a.append("景兆","先生，内置音乐打开失败（"+OfflineAsr.humanErr(e)+"）。手机存储可能不够了，或先听电台。")); } }).start(); }
    static void playSong(MainActivity a,Song s,boolean openCard){
        radioIdx=-1; builtinIdx=-1; startSource(a,s.uri,s.title,s.artist,SRC_LOCAL,openCard); }
    static void playRadio(MainActivity a,int idx,boolean openCard){
        radioIdx=idx; localIdx=-1; builtinIdx=-1;
        startSource(a,radioUrl(idx),RADIO[idx][1],"SomaFM · "+RADIO[idx][2],SRC_RADIO,openCard); }
    // 手动暂停：清掉一切自动续播意图。通话中先生按了暂停，挂断后绝不能自己响起来；
    // 耳机断开后按暂停同理。焦点/耳机触发的暂停走 pauseInternal，不清自己的标记。
    static void pausePlayback(MainActivity a){
        pausedByFocus=false; pausedByNoisy=false; focusBlocked=false;
        pauseInternal(a); }
    static void pauseInternal(MainActivity a){
        wantPlay=false; fadeGen++; // 取消进行中的淡入，免得暂停后音量还自己爬
        if(src==SRC_RADIO){ // 直播暂停=断开，继续时重连到直播边缘，不播旧缓冲
            radioPaused=true; prepared=false; buffering=false;
            try{ if(mp!=null) mp.reset(); }catch(Exception e){} }
        else try{ if(mp!=null&&prepared&&mp.isPlaying()) mp.pause(); }catch(Exception e){}
        if(a!=null) refreshCard(a); }
    static void resumePlayback(MainActivity a){
        if(src==SRC_NONE){ pickAndPlay(a,""); return; }
        pausedByNoisy=false; // 先生明确要接着听，哪怕现在是外放也尊重他
        registerNoisy(a);
        if(!prepared){ startSource(a,curUri,curTitle,curArtist,src,false); return; }
        wantPlay=true;
        if(!requestFocus(a)){ // 通话中点继续：排队等挂断，不硬闯进通话里出声
            focusBlocked=true; pausedByFocus=true;
            toast(a,"先生，正在通话，挂断后自动接着放。");
            refreshCard(a); return; }
        focusBlocked=false; pausedByFocus=false;
        hintIfSystemMuted(a);
        duckWhileSpeaking(a);
        try{ if(mp!=null&&prepared) mp.start(); startedAt=System.currentTimeMillis(); }catch(Exception e){}
        startFade(a); // 续播淡入：耳机刚戴上/挂断瞬间不炸耳朵
        refreshCard(a); }
    static void stopPlayback(MainActivity a){
        wantPlay=false; prepared=false; buffering=false; radioPaused=false;
        // 停止后焦点回来（挂断）绝不复活：自动续播标记全清，延迟焦点一并放弃
        pausedByFocus=false; pausedByNoisy=false; focusBlocked=false; fadeGen++;
        try{ if(mp!=null){ mp.stop(); } }catch(Exception e){}
        try{ if(mp!=null) mp.reset(); }catch(Exception e){}
        abandonFocus(a); unregisterNoisy(); refreshCard(a); }
    // 上一首/下一首：本地在歌单内走（随机模式随机），电台切频道
    static void step(MainActivity a,int dir,boolean announceIt){
        if(src==SRC_RADIO){
            int n=((radioIdx<0?0:radioIdx)+dir+RADIO.length)%RADIO.length;
            playRadio(a,n,false);
            if(announceIt) announce(a,"先生，切到 SomaFM "+RADIO[n][1]+"，"+RADIO[n][2]+"，直播中。");
            else refreshCard(a);
            return; }
        if(src==SRC_LOCAL&&builtinIdx>=0){
            // 内置音乐在内置库里轮换，别去本地歌单里找（没授权时歌单是空的，会误报没法切）
            int n=((builtinIdx+dir)%BUILTIN.length+BUILTIN.length)%BUILTIN.length;
            playBuiltin(a,n,announceIt);
            return; }
        if(src==SRC_LOCAL){
            ensureLocalList(a,false,()->{
                if(localList==null||localList.isEmpty()){
                    a.append("景兆","先生，本地歌单是空的，没法切。说「听电台」我放电台。"); return; }
                int cur=localIdx>=0?localIdx:indexOfUri(curUri);
                int n;
                if(shuffle&&dir>0&&localList.size()>1){ do{ n=new Random().nextInt(localList.size()); }while(n==cur); }
                else n=((cur<0?0:cur)+dir+localList.size())%localList.size();
                localIdx=n; Song s=localList.get(n); playSong(a,s,false);
                if(announceIt) announce(a,"先生，"+(dir>0?"下一首":"上一首")+"：《"+s.title+"》"
                    +(s.artist.isEmpty()?"":" — "+s.artist)+"。");
                else refreshCard(a); });
            return; }
        if(announceIt) a.append("景兆","先生，还没开始放。说「听歌」我为您选一首。"); }
    static int indexOfUri(String uri){
        if(localList==null) return -1;
        for(int i=0;i<localList.size();i++) if(localList.get(i).uri.equals(uri)) return i;
        return -1; }

    // ---------- 音量 / duck / 音频焦点 ----------
    static int vol(MainActivity a){
        if(volPct<0) volPct=a.sp.getInt("music_vol",65); // 新用户默认别太响，耳机里 80 起步偏炸
        return Math.max(0,Math.min(100,volPct)); }
    static void setVol(MainActivity a,int pct){
        int old=vol(a);
        volPct=Math.max(0,Math.min(100,pct));
        a.sp.edit().putInt("music_vol",volPct).apply(); applyVolume(a);
        // 音量一下跳太高（走路误拖/语音说到 100）：淡入爬上去，不瞬间炸耳朵
        if(volPct-old>25&&isPlaying()){ fadeMul=0.25f; applyVolume(a); startFade(a); } }
    static boolean focusDuck=false, manualDuck=false, pausedByFocus=false;
    static boolean focusBlocked=false;   // 焦点被通话等占着：只缓冲/排队，不出声
    static boolean pausedByNoisy=false;  // 耳机拔出自动暂停：焦点回来也不自动外放
    static float voiceDuckFactor=1f;     // 先生说话时音乐让路系数（1=不压）
    static int voiceDuckGen=0;
    static float fadeMul=1f; static int fadeGen=0; // 起播/续播淡入系数
    static void applyVolume(MainActivity a){
        if(mp==null) return;
        float v=vol(a)/100f*fadeMul*voiceDuckFactor;
        // 导航/播报时压到 12%：原 18% 在满音量下仍盖人声，路口听不清转弯最危险
        if(focusDuck||manualDuck) v*=0.12f;
        try{ mp.setVolume(v,v); }catch(Exception e){} }
    // 淡入：约 0.9 秒从低爬到目标音量。世代计数防叠加，暂停/停止即取消。
    static void startFade(MainActivity a){
        final int my=++fadeGen; fadeMul=0.15f; applyVolume(a);
        a.h.postDelayed(new Runnable(){ public void run(){
            if(my!=fadeGen) return;
            fadeMul=Math.min(1f,fadeMul+0.15f);
            MainActivity act=lastA.get(); if(act!=null) applyVolume(act);
            if(fadeMul<1f&&act!=null) act.h.postDelayed(this,130); } },130); }
    static boolean ownSpeaking(MainActivity a){
        boolean speaking=OfflineTts.isSpeaking()||a.ttsQueue>0;
        try{ speaking=speaking||(a.tts!=null&&a.tts.isSpeaking()); }catch(Exception e){}
        return speaking; }
    static void toast(MainActivity a,String s){
        try{ Toast.makeText(a,s,Toast.LENGTH_SHORT).show(); }catch(Exception e){} }
    // 系统媒体音量为 0 时卡片显示播放中却没声，先生会以为坏了。
    // 只明说不硬抬：餐厅/教室里先生可能是故意静音，抬回去突然外放更糟。
    static long lastMutedHintAt=0;
    static void hintIfSystemMuted(MainActivity a){
        try{ AudioManager am=(AudioManager)a.getSystemService(Context.AUDIO_SERVICE);
            if(am!=null&&am.getStreamVolume(AudioManager.STREAM_MUSIC)==0
                    &&System.currentTimeMillis()-lastMutedHintAt>60000){
                lastMutedHintAt=System.currentTimeMillis();
                toast(a,"先生，系统媒体音量是 0，按音量加键就能听见。"); }
        }catch(Exception e){} }
    // 先生说话时音乐让路（Voice.listen 调）：聆听/录音/连续/唤醒期间压低，
    // 停听后自动恢复。离线识别没有完成回调给 Voice，靠这里轮询 a.listening
    // 等状态判断停听，三条识别路都覆盖；40 秒上限防状态卡死音乐永久小声
    // （连续/唤醒每轮续听都会重新调本方法续期）。
    static void duckForVoice(MainActivity a,float factor){
        if(a==null||src==SRC_NONE) return;
        voiceDuckFactor=factor; applyVolume(a);
        final int my=++voiceDuckGen;
        final long deadline=System.currentTimeMillis()+40000;
        a.h.postDelayed(new Runnable(){ public void run(){
            if(my!=voiceDuckGen) return;
            boolean keep=a.listening||a.recording||a.continuous||a.wakeMode
                    ||OfflineAsr.isListening();
            if(keep&&System.currentTimeMillis()<deadline){ a.h.postDelayed(this,700); return; }
            // 停听后再等半秒：回复播报马上就来，音乐别抢在播报前先炸一下
            a.h.postDelayed(()->{ if(my!=voiceDuckGen) return;
                if(a.listening||a.recording||OfflineAsr.isListening()){ a.h.postDelayed(this,700); return; }
                voiceDuckFactor=1f;
                MainActivity act=lastA.get(); if(act!=null) applyVolume(act); },500);
        } },700); }
    // 起播/续播撞上自家播报/导航念话：先手动压低，念完恢复（焦点 duck 是另一层，
    // 这里防的是音乐抢焦点后播报方拿不到 duck 回调、两路人声叠在一起）。
    static int duckGen=0;
    static void duckWhileSpeaking(MainActivity a){
        if(src==SRC_NONE||!ownSpeaking(a)) return;
        manualDuck=true; applyVolume(a);
        final int my=++duckGen;
        a.h.postDelayed(new Runnable(){ public void run(){
            if(my!=duckGen) return;
            if(ownSpeaking(a)){ a.h.postDelayed(this,800); return; }
            manualDuck=false;
            MainActivity act=lastA.get(); if(act!=null) applyVolume(act); } },800); }
    // 本模块播报前手动 duck，按字数估时恢复（与焦点 duck 独立叠加，互不误恢复）。
    // 世代计数防叠加：连播两条时第一条的定时器不能把第二条的 duck 提前恢复。
    static void announce(MainActivity a,String msg){
        a.reply(msg);
        if(src==SRC_NONE) return;
        manualDuck=true; applyVolume(a);
        final int my=++duckGen;
        long ms=Math.min(15000,900L+msg.length()*240L);
        a.h.postDelayed(()->{ if(my!=duckGen) return;
            // 估时到了但还在出声（离线合成慢）就再等一轮，别把音量顶回去盖住播报
            if(ownSpeaking(a)){
                a.h.postDelayed(()->{ if(my==duckGen){ manualDuck=false;
                    MainActivity act=lastA.get(); if(act!=null) applyVolume(act); } },2500);
                return; }
            manualDuck=false; MainActivity act=lastA.get();
            if(act!=null) applyVolume(act); },ms); }
    static AudioManager.OnAudioFocusChangeListener focusListener=null;
    static AudioFocusRequest focusReq=null;
    // 返回是否拿到焦点。通话等占用时请求延迟焦点：先排队不出声，
    // 挂断后系统发 GAIN 自动续播，而不是硬闯进通话或点了没反应。
    static boolean requestFocus(MainActivity a){
        try{ AudioManager am=(AudioManager)a.getSystemService(Context.AUDIO_SERVICE);
            if(am==null) return true;
            if(focusListener==null) focusListener=change->{
                MainActivity act=lastA.get(); if(act==null) return;
                if(change==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK){
                    // 导航播报/提示音：压低音乐。恢复时机见 duckRestorePoll，
                    // 要分清是自家播报还是外部导航，不能一律 1.6 秒顶回去。
                    focusDuck=true; applyVolume(act); duckRestorePoll(act); }
                else if(change==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT){
                    // 来电等短暂占用：正在播或缓冲中（wantPlay）都要停，
                    // 只看 isPlaying 会让缓冲完的歌在通话里突然出声。
                    if(isPlaying()||wantPlay){
                        pausedByFocus=true; focusBlocked=true; pauseInternal(act); } }
                else if(change==AudioManager.AUDIOFOCUS_LOSS){
                    // 永久失去（别的播放器接管等）：停且不自动续，别跟人家抢。
                    pausedByFocus=false; focusBlocked=false;
                    if(isPlaying()||wantPlay) pauseInternal(act); }
                else if(change==AudioManager.AUDIOFOCUS_GAIN){
                    focusDuck=false; focusBlocked=false; applyVolume(act);
                    // 耳机已拔出时不自动续：挂断后突然外放正是要防的场景
                    if(pausedByFocus&&!pausedByNoisy){
                        pausedByFocus=false; resumePlayback(act); } } };
            if(Build.VERSION.SDK_INT>=26){
                if(focusReq==null) focusReq=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAcceptsDelayedFocusGain(true)
                    .setOnAudioFocusChangeListener(focusListener,a.h).build();
                int r=am.requestAudioFocus(focusReq);
                return r==AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            }
            return true;
        }catch(Exception e){ return true; } }
    static void abandonFocus(MainActivity a){
        try{ AudioManager am=(AudioManager)a.getSystemService(Context.AUDIO_SERVICE); if(am==null) return;
            if(Build.VERSION.SDK_INT>=26&&focusReq!=null) am.abandonAudioFocusRequest(focusReq);
        }catch(Exception e){} focusDuck=false; manualDuck=false; }
    // 焦点 duck 恢复：自家 TTS 的 transient 焦点不 abandon，GAIN 可能不回来，
    // 停说后要主动恢复；但外部导航（高德等）duck 时自家没在说话，
    // 旧逻辑 1.6 秒就把音量顶回去，正好盖住人家念的转弯。
    // 分法：duck 后 2.5 秒内自家播报出现过 = 自家的，念完恢复；
    // 一直没出现 = 外部的，老实等系统 GAIN，不自作主张。
    static int duckEpisode=0;
    static void duckRestorePoll(MainActivity a){
        final int ep=++duckEpisode;
        final long t0=System.currentTimeMillis();
        final boolean[] ownSeen={ownSpeaking(a)};
        a.h.postDelayed(new Runnable(){ public void run(){
            if(ep!=duckEpisode||!focusDuck) return;
            if(ownSpeaking(a)) ownSeen[0]=true;
            if(ownSeen[0]&&!ownSpeaking(a)){
                focusDuck=false;
                MainActivity act=lastA.get(); if(act!=null) applyVolume(act);
                return; }
            if(!ownSeen[0]&&System.currentTimeMillis()-t0>2500) return; // 外部 duck，等 GAIN
            a.h.postDelayed(this,700); } },700); }
    // ---------- 耳机拔出/蓝牙断开自动暂停 ----------
    // 没有这个，耳机一拔音乐直接外放：教室/餐厅/夜里最社死的故障。
    // 注册在 ApplicationContext 上，关卡片/Activity 重建都不丢；停止播放时注销。
    static BroadcastReceiver noisyReceiver=null;
    static Context noisyCtx=null;
    static void registerNoisy(MainActivity a){
        if(noisyReceiver!=null||a==null) return;
        try{
            noisyReceiver=new BroadcastReceiver(){
                public void onReceive(Context c,Intent i){
                    if(AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(i.getAction()))
                        onNoisy(); } };
            noisyCtx=a.getApplicationContext();
            IntentFilter f=new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
            if(Build.VERSION.SDK_INT>=33)
                noisyCtx.registerReceiver(noisyReceiver,f,Context.RECEIVER_NOT_EXPORTED);
            else noisyCtx.registerReceiver(noisyReceiver,f);
        }catch(Exception e){ noisyReceiver=null; noisyCtx=null; } }
    static void unregisterNoisy(){
        try{ if(noisyReceiver!=null&&noisyCtx!=null) noisyCtx.unregisterReceiver(noisyReceiver); }
        catch(Exception e){}
        noisyReceiver=null; noisyCtx=null; }
    static void onNoisy(){
        if(!isPlaying()&&!wantPlay) return; // 本来就暂停着，拔耳机不用做任何事
        pausedByNoisy=true; pausedByFocus=false; focusBlocked=false;
        MainActivity act=lastA.get();
        pauseInternal(act); // act 为 null 时也停播放器，只是不刷卡片
        if(act!=null){
            act.append("景兆","先生，耳机断开了，音乐已暂停，免得突然外放。"
                    +"想接着听点播放，或说「继续播放」。");
            toast(act,"耳机断开，音乐已暂停，先生。"); } }

    // ---------- 本地音乐：权限 + MediaStore ----------
    static String audioPerm(){
        return Build.VERSION.SDK_INT>=33?"android.permission.READ_MEDIA_AUDIO"
                                         :"android.permission.READ_EXTERNAL_STORAGE"; }
    static boolean hasAudioPerm(MainActivity a){
        return a.checkSelfPermission(audioPerm())==0; } // 0=PERMISSION_GRANTED
    // 可选接线：主工程 onRequestPermissionsResult 里调 Music.onPermissionResult(this,rc,res)
    // 不接也能用——授权后用户再点「本地歌曲」即可。
    public static void onPermissionResult(MainActivity a,int rc,int[] res){
        if(rc!=42||a==null) return;
        if(res.length>0&&res[0]==0){ localList=null; localListDialog(a); }
        else a.append("景兆","先生，音乐权限没开，我读不到手机里的歌。电台照样能听；想听本地的，去系统设置给景兆开「音乐和音频」权限。"); }
    interface Cb{ void run(); }
    interface HitCb{ void run(Song s); }
    static void ensureLocalList(MainActivity a,boolean force,Cb cb){
        if(!force&&localList!=null&&System.currentTimeMillis()-localListAt<5*60000){ cb.run(); return; }
        if(!hasAudioPerm(a)){ localList=new ArrayList<>(); cb.run(); return; }
        new Thread(()->{ ArrayList<Song> list=queryLocal(a,null);
            a.h.post(()->{ localList=list; localListAt=System.currentTimeMillis();
                if(src==SRC_LOCAL) localIdx=indexOfUri(curUri);
                cb.run(); }); }).start(); }
    static void searchLocal(MainActivity a,String q,HitCb cb){
        new Thread(()->{ ArrayList<Song> hits=queryLocal(a,q);
            Song hit=hits.isEmpty()?null:hits.get(0);
            a.h.post(()->cb.run(hit)); }).start(); }
    static ArrayList<Song> queryLocal(MainActivity a,String q){
        ArrayList<Song> out=new ArrayList<>();
        try{
            String[] proj={MediaStore.Audio.Media._ID,MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,MediaStore.Audio.Media.ALBUM,MediaStore.Audio.Media.DURATION};
            String sel=MediaStore.Audio.Media.IS_MUSIC+"!=0 AND "+MediaStore.Audio.Media.DURATION+">5000";
            String[] args=null;
            if(q!=null&&!q.isEmpty()){
                sel+=" AND ("+MediaStore.Audio.Media.TITLE+" LIKE ? OR "+MediaStore.Audio.Media.ARTIST+" LIKE ?)";
                String like="%"+q.replace("%","").replace("_","")+"%"; args=new String[]{like,like}; }
            Cursor c=a.getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                proj,sel,args,MediaStore.Audio.Media.TITLE+" COLLATE NOCASE ASC");
            if(c!=null){ int iId=c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID),
                    iT=c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE),
                    iA=c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST),
                    iAl=c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM),
                    iD=c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION);
                while(c.moveToNext()&&out.size()<800){ Song s=new Song();
                    long id=c.getLong(iId);
                    s.uri=ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,id).toString();
                    s.title=c.getString(iT); if(s.title==null||s.title.isEmpty()) s.title="未知歌曲";
                    s.artist=c.getString(iA); if(s.artist==null||s.artist.equals("<unknown>")) s.artist="";
                    s.album=c.getString(iAl); if(s.album==null) s.album="";
                    s.durMs=c.getLong(iD); out.add(s); }
                c.close(); }
        }catch(Exception e){}
        return out; }
    static void localListDialog(MainActivity a){
        lastA=new WeakReference<>(a);
        if(!hasAudioPerm(a)){
            a.hudShow(a.hud("本地歌曲").setMessage("先生，要读您手机里的歌，需要「音乐和音频」权限。\n\n点「去授权」后系统会弹窗，允许即可；不给也没关系，SomaFM 电台照样能听。")
                .setPositiveButton("去授权",(d,w)->a.requestPermissions(new String[]{audioPerm()},42))
                .setNeutralButton("听电台",(d,w)->radioList(a))
                .setNegativeButton("算了",null));
            return; }
        a.append("景兆","先生，我看看您手机里有哪些歌…");
        ensureLocalList(a,true,()->{
            if(localList==null||localList.isEmpty()){
                a.hudShow(a.hud("本地歌曲").setMessage("先生，您手机里没找到本地歌曲（或都是录音/铃声，已过滤）。\n\n先听 SomaFM 免费电台吧，都是 App 内直接播。")
                    .setPositiveButton("听电台",(d,w)->radioList(a))
                    .setNegativeButton("知道了",null));
                return; }
            String[] items=new String[localList.size()];
            for(int i=0;i<items.length;i++){ Song s=localList.get(i);
                items[i]=(i==localIdx&&src==SRC_LOCAL?"▶ ":"")+s.title
                    +(s.artist.isEmpty()?"":" — "+s.artist)+" · "+fmt(s.durMs); }
            a.hudShow(a.hud("本地歌曲 · 共"+items.length+"首").setAdapter(a.hudAdapter(items),(d,w)->{
                localIdx=w; Song s=localList.get(w); playSong(a,s,true);
                announce(a,"先生，播放《"+s.title+"》"+(s.artist.isEmpty()?"":" — "+s.artist)+"。"); })); }); }
    static void radioList(MainActivity a){
        lastA=new WeakReference<>(a);
        String[] items=new String[RADIO.length];
        for(int i=0;i<items.length;i++)
            items[i]=(i==radioIdx&&src==SRC_RADIO?"▶ ":"")+RADIO[i][1]+" · "+RADIO[i][2];
        a.hudShow(a.hud("SomaFM 电台 · 免费直播").setAdapter(a.hudAdapter(items),(d,w)->{
            playRadio(a,w,true);
            announce(a,"先生，为您切到 SomaFM "+RADIO[w][1]+"，"+RADIO[w][2]+"，直播中。"); })); }

    // ---------- 上次播放恢复（进程重启后卡片仍能一键续播） ----------
    static void saveLast(MainActivity a){
        a.sp.edit().putInt("music_src",src).putString("music_uri",curUri)
            .putString("music_title",curTitle).putString("music_artist",curArtist)
            .putInt("music_radio",radioIdx).apply(); }
    static void restoreLast(MainActivity a){
        int s=a.sp.getInt("music_src",SRC_NONE); String uri=a.sp.getString("music_uri","");
        if(s==SRC_NONE||uri.isEmpty()) return;
        src=s; curUri=uri; curTitle=a.sp.getString("music_title","");
        curArtist=a.sp.getString("music_artist",""); radioIdx=a.sp.getInt("music_radio",-1);
        builtinIdx=-1;
        for(int i=0;i<BUILTIN.length;i++) if(BUILTIN[i][1].equals(curTitle)) builtinIdx=i;
        prepared=false; wantPlay=false; radioPaused=(s==SRC_RADIO); }

    // ---------- 音乐小卡片 ----------
    static class Card{ MainActivity act; AlertDialog dlg; TextView tag,title,artist,time,volPctTv,state;
        SeekBar seek,volSeek; Button playBtn,shuffleBtn; boolean dragging=false,volDragging=false; Runnable tick; }
    static Card card=null;
    // 卡片按钮单手化：最小 52dp 高（通用按钮 44dp 走路/油手易点偏），
    // 内边距加大，字号由调用方给。宽度由各行权重等分，不再挤成一排。
    static Button chip(MainActivity a,String s,int textSize){
        Button b=a.btn(s); b.setTextSize(textSize);
        b.setMinHeight(a.dp(52)); b.setMinimumHeight(a.dp(52));
        b.setPadding(a.dp(12),a.dp(10),a.dp(12),a.dp(10)); return b; }
    static void showCard(final MainActivity a){
        LinearLayout root=new LinearLayout(a); root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(a.dp(20),a.dp(6),a.dp(20),a.dp(2));
        Card c=new Card(); c.act=a; card=c;
        c.tag=a.tv("",11,MainActivity.HUD_CYAN); root.addView(c.tag);
        c.title=a.tv("",20,MainActivity.HUD_TEXT); c.title.setTypeface(Typeface.DEFAULT_BOLD);
        c.title.setMaxLines(2); c.title.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tp=new LinearLayout.LayoutParams(-1,-2); tp.topMargin=a.dp(4);
        root.addView(c.title,tp);
        c.artist=a.tv("",13,MainActivity.HUD_DIM); c.artist.setSingleLine(true);
        c.artist.setEllipsize(TextUtils.TruncateAt.END); root.addView(c.artist);
        c.state=a.tv("",12,MainActivity.HUD_CYAN); root.addView(c.state);
        // 进度条（本地可拖，电台显示直播）：上下内边距加高热区，
        // 单手拇指不用精确对准细线；与下方按钮拉开距离防误触跳进度。
        c.seek=new SeekBar(a); c.seek.setMax(1000);
        c.seek.setPadding(a.dp(8),a.dp(14),a.dp(8),a.dp(14));
        c.seek.setMinimumHeight(a.dp(48));
        tintSeek(c.seek);
        LinearLayout.LayoutParams skp=new LinearLayout.LayoutParams(-1,-2); skp.topMargin=a.dp(10);
        root.addView(c.seek,skp);
        c.time=a.tv("0:00 / 0:00",12,MainActivity.HUD_DIM); c.time.setGravity(Gravity.CENTER);
        root.addView(c.time);
        c.seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar sb,int p,boolean fromUser){
                if(fromUser&&src==SRC_LOCAL){ long dur=durationMs();
                    c.time.setText(fmt(dur*p/1000)+" / "+fmt(dur)); } }
            public void onStartTrackingTouch(SeekBar sb){ c.dragging=true; }
            public void onStopTrackingTouch(SeekBar sb){ c.dragging=false;
                if(src==SRC_LOCAL&&prepared&&mp!=null){
                    try{ mp.seekTo((int)(durationMs()*sb.getProgress()/1000)); }catch(Exception e){} }
                refreshCard(a); } });
        // 播放控制：播放键最大居中（拇指最容易够到的位置），上一首/下一首等宽分列两侧，
        // 三键等分整行宽度，走路颠簸时点偏的概率比原来挤在中间一小簇低得多。
        LinearLayout ctl=new LinearLayout(a); ctl.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(-1,-2); cp.topMargin=a.dp(12);
        Button prev=chip(a,"上一首",15); prev.setOnClickListener(v->step(a,-1,false));
        c.playBtn=chip(a,"播放",17);
        c.playBtn.setOnClickListener(v->{
            if(src==SRC_NONE) pickAndPlay(a,"");
            else if(isPlaying()||wantPlay) pausePlayback(a); // 排队等焦点时点它=取消排队
            else resumePlayback(a);
            refreshCard(a); });
        Button next=chip(a,"下一首",15); next.setOnClickListener(v->step(a,1,false));
        LinearLayout.LayoutParams prevLp=new LinearLayout.LayoutParams(0,a.dp(56),1f);
        prevLp.rightMargin=a.dp(6); ctl.addView(prev,prevLp);
        ctl.addView(c.playBtn,new LinearLayout.LayoutParams(0,a.dp(64),1.3f));
        LinearLayout.LayoutParams nextLp=new LinearLayout.LayoutParams(0,a.dp(56),1f);
        nextLp.leftMargin=a.dp(6); ctl.addView(next,nextLp);
        root.addView(ctl,cp);
        // 音量：条加高热区；拖动时只更新数字、松手才生效（大跳变由 setVol 淡入），
        // 走路误碰音量条不会当场炸耳朵，松手前还能拖回去。
        LinearLayout vrow=new LinearLayout(a); vrow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams vp=new LinearLayout.LayoutParams(-1,-2); vp.topMargin=a.dp(12);
        vrow.addView(a.tv("音量",13,MainActivity.HUD_DIM));
        c.volSeek=new SeekBar(a); c.volSeek.setMax(100); c.volSeek.setProgress(vol(a)); tintSeek(c.volSeek);
        c.volSeek.setPadding(a.dp(8),a.dp(14),a.dp(8),a.dp(14));
        c.volSeek.setMinimumHeight(a.dp(48));
        vrow.addView(c.volSeek,new LinearLayout.LayoutParams(0,-2,1));
        c.volPctTv=a.tv(vol(a)+"%",13,MainActivity.HUD_DIM); vrow.addView(c.volPctTv);
        c.volSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar sb,int p,boolean fromUser){
                if(fromUser) c.volPctTv.setText(p+"%"); }
            public void onStartTrackingTouch(SeekBar sb){ c.volDragging=true; }
            public void onStopTrackingTouch(SeekBar sb){ c.volDragging=false; setVol(a,sb.getProgress()); } });
        root.addView(vrow,vp);
        // 来源切换：原来四键挤一行（窄屏还会溢出截断），改 2x2 等宽大按钮，
        // 单手拇指点哪个都不会误伤邻居。
        Button bLocal=chip(a,"本地歌曲",14); bLocal.setOnClickListener(v->localListDialog(a));
        Button bRadio=chip(a,"电台频道",14); bRadio.setOnClickListener(v->radioList(a));
        Button bPick=chip(a,"为我选歌",14); bPick.setOnClickListener(v->pickAndPlay(a,""));
        c.shuffleBtn=chip(a,"随机：关",14);
        c.shuffleBtn.setOnClickListener(v->{ shuffle=!shuffle; refreshCard(a);
            a.append("景兆",shuffle?"随机播放已开，先生。":"顺序播放，先生。"); });
        LinearLayout srow1=new LinearLayout(a);
        LinearLayout.LayoutParams sp1=new LinearLayout.LayoutParams(-1,-2); sp1.topMargin=a.dp(12);
        LinearLayout.LayoutParams halfL=new LinearLayout.LayoutParams(0,a.dp(52),1f);
        halfL.rightMargin=a.dp(6);
        srow1.addView(bLocal,halfL);
        srow1.addView(bRadio,new LinearLayout.LayoutParams(0,a.dp(52),1f));
        root.addView(srow1,sp1);
        LinearLayout srow2=new LinearLayout(a);
        LinearLayout.LayoutParams sp2=new LinearLayout.LayoutParams(-1,-2); sp2.topMargin=a.dp(8);
        LinearLayout.LayoutParams halfL2=new LinearLayout.LayoutParams(0,a.dp(52),1f);
        halfL2.rightMargin=a.dp(6);
        srow2.addView(bPick,halfL2);
        srow2.addView(c.shuffleBtn,new LinearLayout.LayoutParams(0,a.dp(52),1f));
        root.addView(srow2,sp2);
        TextView hint=a.tv("关掉卡片音乐继续播；耳机拔出自动暂停；说「暂停音乐」「下一首」也能控制。",11,MainActivity.HUD_HINT);
        hint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hp=new LinearLayout.LayoutParams(-1,-2); hp.topMargin=a.dp(10);
        root.addView(hint,hp);
        c.dlg=a.hudShow(a.hud("音乐 · 景兆").setView(root)
            .setNeutralButton("停止播放",(d,w)->stopPlayback(a))
            .setNegativeButton("关闭",null));
        // 底部「停止播放/关闭」同样放大到 52dp，单手收尾不用瞄
        for(int which:new int[]{AlertDialog.BUTTON_NEUTRAL,AlertDialog.BUTTON_NEGATIVE}){
            Button db=c.dlg.getButton(which);
            if(db!=null){ db.setMinHeight(a.dp(52)); db.setMinimumHeight(a.dp(52)); } }
        Button stopBtn=c.dlg.getButton(AlertDialog.BUTTON_NEUTRAL);
        if(stopBtn!=null) stopBtn.setOnClickListener(v->{ stopPlayback(a); refreshCard(a);
            a.append("景兆","音乐停了，先生。卡片还开着，想听点播放即可。"); });
        c.tick=()->{ if(card==c&&c.dlg!=null&&c.dlg.isShowing()){ refreshCard(a); a.h.postDelayed(c.tick,500); } };
        c.dlg.setOnDismissListener(d->{ if(card==c) card=null; }); // 只关卡片，不停音乐
        refreshCard(a); a.h.postDelayed(c.tick,500); }
    static void tintSeek(SeekBar sb){
        try{ ColorStateList cyan=ColorStateList.valueOf(MainActivity.HUD_CYAN);
            sb.setProgressTintList(cyan); sb.setThumbTintList(cyan);
            sb.setProgressBackgroundTintList(ColorStateList.valueOf(0x33FF3B2A)); }catch(Exception e){} }
    static long durationMs(){
        try{ if(mp!=null&&prepared){ int d=mp.getDuration(); if(d>0) return d; } }catch(Exception e){}
        if(src==SRC_LOCAL&&localList!=null&&localIdx>=0&&localIdx<localList.size())
            return localList.get(localIdx).durMs;
        return 0; }
    static String fmt(long ms){ if(ms<0) ms=0; long s=ms/1000;
        return (s/60)+":"+String.format(Locale.ROOT,"%02d",s%60); }
    static void refreshCard(MainActivity a){
        Card c=card; if(c==null||c.dlg==null||!c.dlg.isShowing()) return;
        if(src==SRC_NONE){ c.tag.setText("音乐 · 未播放"); c.title.setText("还没选歌，先生");
            c.artist.setText("点「为我选歌」，或从本地歌曲 / 电台频道里挑");
            c.state.setText(""); c.seek.setEnabled(false); c.seek.setProgress(0);
            c.time.setText("0:00 / 0:00"); c.playBtn.setText("▶ 为我选歌"); }
        else{
            c.tag.setText(src==SRC_RADIO?"SomaFM 电台 · 直播":"本地音乐");
            c.title.setText(curTitle.isEmpty()?"未知歌曲":curTitle);
            c.artist.setText(curArtist);
            // 状态说清为什么没声：耳机断开/通话排队/缓冲/暂停，先生不用猜是不是坏了
            c.state.setText(pausedByNoisy?"耳机断开，已暂停（点播放外放）"
                :focusBlocked?"通话中，挂断后自动接着放"
                :buffering?"缓冲中…":isPlaying()?(src==SRC_RADIO?"● 直播中":"● 播放中")
                :wantPlay?"缓冲中…":"已暂停");
            c.playBtn.setText(isPlaying()||wantPlay?"暂停":"▶ 播放");
            if(src==SRC_RADIO){ c.seek.setEnabled(false);
                if(!c.dragging) c.seek.setProgress(1000);
                long el=isPlaying()&&startedAt>0?System.currentTimeMillis()-startedAt:0;
                c.time.setText("直播中 · 已播 "+fmt(el)); }
            else{ c.seek.setEnabled(prepared);
                long dur=durationMs(), pos=0;
                try{ if(mp!=null&&prepared) pos=mp.getCurrentPosition(); }catch(Exception e){}
                if(!c.dragging&&dur>0) c.seek.setProgress((int)(pos*1000/dur));
                if(!c.dragging) c.time.setText(fmt(pos)+" / "+fmt(dur)); } }
        c.shuffleBtn.setText("随机："+(shuffle?"开":"关"));
        // 拖音量时别被 500ms 刷新拽回去（松手才生效，拖动中 vol 还是旧值）
        if(!c.volDragging&&c.volSeek.getProgress()!=vol(a)){
            c.volSeek.setProgress(vol(a)); c.volPctTv.setText(vol(a)+"%"); } }
}
