package com.zhaofan.hermes;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.media.AudioManager;
import android.os.Build;
import android.provider.MediaStore;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;

// ===== 景兆 1.8 路3 · 娱乐 =====
// 音乐播放控制 / 笑话故事(本地库) / 游戏小互动 / HUD壁纸生成
// 入口: handle(a,s) 指令驱动, 返回 true 表示已处理; menu(a) 娱乐菜单
public class Lane3 {
    static final Random RND=new Random();
    static Bitmap lastBmp=null; static int lastColor=1;

    // ---------- 入口 ----------
    public static boolean handle(MainActivity a,String s){
        if(a==null||s==null) return false;
        String t=s.trim(); if(t.isEmpty()) return false;
        try{
            // 退出/菜单优先
            if(t.contains("退出游戏")||t.contains("结束游戏")||t.equals("不玩了")||t.contains("不玩了")){
                clearGame(a); a.reply("好的，先生，游戏先到这里。想玩了随时喊我。"); return true; }
            if(t.equals("娱乐")||t.contains("娱乐菜单")||t.contains("玩游戏")||t.equals("游戏")){
                menu(a); return true; }
            // 1 音乐控制
            if(music(a,t)) return true;
            // 4 壁纸
            if(t.contains("壁纸")&&(t.contains("生成")||t.contains("换")||t.contains("设")||t.contains("来")||t.contains("做")||t.length()<=4)){
                int c=colorOf(t);
                if(c>=0){ showWallpaper(a,c); }
                else colorMenu(a);
                return true; }
            // 2 笑话 / 故事
            if(t.contains("笑话")&&(t.contains("讲")||t.contains("来")||t.contains("说")||t.contains("听")||t.length()<=4)){
                tellJoke(a); return true; }
            if(t.contains("故事")&&(t.contains("讲")||t.contains("来")||t.contains("说")||t.contains("听")||t.length()<=5)){
                tellStory(a); return true; }
            // 3 游戏: 开局
            if(t.contains("猜数字")){ startGuess(a); return true; }
            if(t.contains("成语接龙")||t.equals("接龙")){ startIdiom(a); return true; }
            if(t.contains("石头剪刀布")){ startRps(a); return true; }
            if(t.contains("骰子")&&(t.contains("掷")||t.contains("扔")||t.contains("摇")||t.contains("来")||t.length()<=5)){ dice(a,t); return true; }
            if(t.contains("硬币")&&(t.contains("抛")||t.contains("扔")||t.contains("掷")||t.contains("翻")||t.length()<=5)){ coin(a); return true; }
            if(t.contains("抽签")||t.contains("求签")||t.contains("抽一签")){ lot(a); return true; }
            // 3 游戏: 多轮续接
            String game=a.sp.getString("lane3_game","");
            if(game.equals("guess")&&guessTurn(a,t)) return true;
            if(game.equals("idiom")&&idiomTurn(a,t)) return true;
            if(game.equals("rps")&&rpsTurn(a,t)) return true;
            // 直接出拳也可开局: "我出石头"
            if((t.startsWith("我出")||t.startsWith("出"))&&(t.contains("石头")||t.contains("剪刀")||t.contains("布"))){
                a.sp.edit().putString("lane3_game","rps").apply(); return rpsTurn(a,t); }
        }catch(Exception e){ a.reply("先生，刚才这一下没处理好"
            +(e.getMessage()==null?"。":"："+e.getMessage()+"。")); return true; }
        return false;
    }

    public static void menu(final MainActivity a){
        final String[] cmds={"暂停音乐","继续播放","下一首","上一首","音量大一点","音量小一点",
            "讲个笑话","讲个故事","猜数字","成语接龙","石头剪刀布",
            "掷骰子","抛硬币","抽签","生成壁纸","退出游戏"};
        MainActivity.VItem[] items={
            new MainActivity.VItem("MEDIA","暂停音乐","暂停系统媒体播放",null),
            new MainActivity.VItem("MEDIA","继续播放","恢复系统媒体播放",null),
            new MainActivity.VItem("MEDIA","下一首","切到下一首",null),
            new MainActivity.VItem("MEDIA","上一首","切回上一首",null),
            new MainActivity.VItem("MEDIA","音量大一点","调高媒体音量",null),
            new MainActivity.VItem("MEDIA","音量小一点","调低媒体音量",null),
            new MainActivity.VItem("PLAY","讲个笑话","来一段解闷",null),
            new MainActivity.VItem("PLAY","讲个故事","讲一段小故事",null),
            new MainActivity.VItem("PLAY","猜数字（1-100）","我报数，您猜大小",null),
            new MainActivity.VItem("PLAY","成语接龙","按尾字接下一个成语",null),
            new MainActivity.VItem("PLAY","石头剪刀布","一局定胜负",null),
            new MainActivity.VItem("PLAY","掷骰子","随机 1-6",null),
            new MainActivity.VItem("PLAY","抛硬币","正反随机",null),
            new MainActivity.VItem("PLAY","抽签","随机抽一支签",null),
            new MainActivity.VItem("PLAY","生成壁纸（选色系）","按色系生成粒子壁纸",null),
            new MainActivity.VItem("PLAY","退出当前游戏","结束猜数字 / 成语接龙",null),
        };
        a.showVizorMenu("ENTERTAINMENT","娱乐",items,idx->handle(a,cmds[idx]));
    }

    static void clearGame(MainActivity a){
        a.sp.edit().remove("lane3_game").remove("lane3_guess_target").remove("lane3_guess_tries")
            .remove("lane3_idiom_last").remove("lane3_idiom_used").remove("lane3_idiom_round").apply();
    }

    // ---------- 1 音乐播放控制 ----------
    static boolean music(MainActivity a,String t){
        AudioManager am=(AudioManager)a.getSystemService(Context.AUDIO_SERVICE);
        if(am==null) return false;
        if(t.contains("暂停音乐")||t.contains("音乐暂停")||t.contains("暂停播放")||t.equals("暂停")){
            if(!am.isMusicActive()){ a.reply("先生，我没检测到正在播放的音乐。先在手机音乐 App 里放一首，我就能替您暂停、切歌或调音量。"); return true; }
            dispatch(am,KeyEvent.KEYCODE_MEDIA_PAUSE);
            a.reply("已暂停，先生。想继续时说「继续播放」。"); return true; }
        if(t.contains("继续播放")||t.contains("恢复播放")||t.contains("播放音乐")||t.equals("播放")){
            dispatch(am,KeyEvent.KEYCODE_MEDIA_PLAY);
            a.reply("已发送播放指令，先生。若没声音，多半是手机音乐 App 还没在播放。"); return true; }
        if(t.contains("下一首")||t.contains("切歌")||t.contains("换首歌")){
            dispatch(am,KeyEvent.KEYCODE_MEDIA_NEXT);
            a.reply(am.isMusicActive()?"下一首，先生。"
                :"已发送下一首指令，先生。若没反应，多半是手机音乐 App 还没在放。"); return true; }
        if(t.contains("上一首")){
            dispatch(am,KeyEvent.KEYCODE_MEDIA_PREVIOUS);
            a.reply(am.isMusicActive()?"上一首，先生。"
                :"已发送上一首指令，先生。若没反应，多半是音乐应用还没在放。"); return true; }
        if(t.contains("取消静音")||t.contains("恢复声音")){
            if(am.getStreamVolume(AudioManager.STREAM_MUSIC)>0){
                a.reply("先生，现在本来就没静音，音量我没动。"); return true; }
            int prev=a.sp.getInt("lane3_vol_prev",-1);
            int max=am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            am.setStreamVolume(AudioManager.STREAM_MUSIC,prev>0?prev:Math.max(1,max/3),AudioManager.FLAG_SHOW_UI);
            a.reply("声音恢复了，先生。"); return true; }
        if(t.contains("静音")){
            int curVol=am.getStreamVolume(AudioManager.STREAM_MUSIC);
            if(curVol==0){ a.reply("先生，已经是静音了。"); return true; }
            a.sp.edit().putInt("lane3_vol_prev",curVol).apply();
            am.setStreamVolume(AudioManager.STREAM_MUSIC,0,AudioManager.FLAG_SHOW_UI);
            a.reply("已静音，先生。说「取消静音」我再恢复。"); return true; }
        if(t.contains("音量")||t.contains("大声")||t.contains("小声")){
            int max=am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int beforeVol=am.getStreamVolume(AudioManager.STREAM_MUSIC);
            if(t.contains("最大")) am.setStreamVolume(AudioManager.STREAM_MUSIC,max,AudioManager.FLAG_SHOW_UI);
            else if(t.contains("最小")) am.setStreamVolume(AudioManager.STREAM_MUSIC,1,AudioManager.FLAG_SHOW_UI);
            else if(t.contains("大")||t.contains("高")||t.contains("加"))
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC,AudioManager.ADJUST_RAISE,AudioManager.FLAG_SHOW_UI);
            else if(t.contains("小")||t.contains("低")||t.contains("减"))
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC,AudioManager.ADJUST_LOWER,AudioManager.FLAG_SHOW_UI);
            else { a.reply("先生，当前媒体音量是百分之"+Math.round(am.getStreamVolume(AudioManager.STREAM_MUSIC)*100f/Math.max(1,max))+"。"); return true; }
            int nowVol=am.getStreamVolume(AudioManager.STREAM_MUSIC);
            int pct=Math.round(nowVol*100f/Math.max(1,max));
            a.reply(nowVol==beforeVol
                ? "先生，音量已经"+(nowVol>=max?"是最大":"到最低")+"了，百分之"+pct+"，没再动。"
                : "音量调好了，先生，现在百分之"+pct+"。"); return true; }
        return false;
    }
    static void dispatch(AudioManager am,int code){
        long now=System.currentTimeMillis();
        am.dispatchMediaKeyEvent(new KeyEvent(now,now,KeyEvent.ACTION_DOWN,code,0));
        am.dispatchMediaKeyEvent(new KeyEvent(now,now,KeyEvent.ACTION_UP,code,0));
    }

    // ---------- 2 笑话 / 故事(本地库, 不联网) ----------
    static void tellJoke(MainActivity a){
        int last=a.sp.getInt("lane3_joke_last",-1), i;
        do{ i=RND.nextInt(JOKES.length); }while(JOKES.length>1&&i==last);
        a.sp.edit().putInt("lane3_joke_last",i).apply();
        a.reply("先生，听好。"+JOKES[i]);
    }
    static void tellStory(MainActivity a){
        int last=a.sp.getInt("lane3_story_last",-1), i;
        do{ i=RND.nextInt(STORIES.length); }while(STORIES.length>1&&i==last);
        a.sp.edit().putInt("lane3_story_last",i).apply();
        a.reply("先生，我给您讲一个小故事。"+STORIES[i]);
    }
    static final String[] JOKES={
        "为什么数学书总是一脸愁容？因为它有太多问题。",
        "我问电脑为什么这么累，它说它开了一整天的窗口。",
        "为什么鱼不玩电脑？因为它怕被网住。",
        "牙刷对牙膏说：你别挤我了，我已经很努力了。",
        "为什么冰箱从不迟到？因为它一直冷静守时。",
        "我家的闹钟和我有仇，它每天都在我睡得最香的时候叫我。",
        "为什么鸡蛋不讲笑话？因为它一开口就裂了。",
        "蚊子去看医生，医生说：你最近是不是总熬夜吸血，气色不太好。",
        "为什么自行车站不稳？因为它只有两条腿，还总想着往前冲。",
        "我对镜子说你真帅，镜子说：彼此彼此，就是你挡着我了。",
        "为什么云朵不去上班？因为它总是飘忽不定。",
        "土豆和番茄打架，土豆说：你别装了，你心里全是汁。",
        "为什么月亮不吃饭？因为它已经圆了。",
        "我问风扇你热吗，它摇头说不热，就是转得有点晕。",
        "为什么书包越来越重？因为知识就是力量，力量有重量。",
        "小明把闹钟调快了十分钟，结果每天多睡十分钟，还觉得自己赚了。",
        "为什么乌龟跑步总输？因为它背着房子，还不舍得放下。",
        "我和影子吵架了，它说我走到哪它跟到哪，一点自由都没有。",
        "为什么茶杯不爱运动？因为它一动就洒，洒了还要被擦。",
        "手机说它电量不足，我说我也一样，咱俩一起躺平充电吧。",
        "为什么雪人怕太阳？因为一见面，它就化了，心都化了。",
        "我问雨伞你累吗，它说不累，就是下雨天总要替人挡风雨。",
        "为什么字典从不生气？因为它把所有难听的话都收起来了，还按顺序排好。",
        "猫说它有九条命，狗说那你还不是天天睡十六个小时。",
        "为什么电梯从不迷路？因为它的人生只有上下，没有左右为难。",
        "我把愿望写在纸飞机上，飞出去三米，掉进了我的作业本里。",
        "为什么海鸥飞在海上？因为它要是飞在湾上，就叫海湾鸥了，听着不吉利。",
        "铅笔对橡皮说：谢谢你，每次我写错，你都替我擦屁股。",
        "为什么星星不眨眼？它们眨了，只是离得太远，你没看清。",
        "我问台灯你亮吗，它说我只照亮你的书，照不亮你的困意。",
        "为什么橙子最会聊天？因为它一开口就汁多话多。",
        "蚂蚁搬家前先开会，会上决定：先搬吃的，面子以后再说。",
        "为什么枕头最懂我？因为我所有的梦话，它都听过，还不往外说。",
        "我对跑步机说咱们一起减肥，它说好，然后它原地不动，我累得半死。"
    };
    static final String[] STORIES={
        "从前山脚下有个小村庄，村口有一口老井。干旱那年，井水只剩浅浅一层，村民们商量着轮流取水，每家每天一桶。有个少年每天取水前，先把井边的落叶捡干净，再把桶轻轻放下去，怕搅浑了水。一个月后下了一场大雨，井水重新涨满。老人说，井记住的不是谁取了多少水，而是谁在它最难的时候，还愿意弯腰。少年后来成了村里的井长，他定的第一条规矩是：取水之前，先看看井。",
        "海边有个修船的老人，手艺好，脾气慢。年轻船主催他快点补好船底，老人说，船底的钉子要一颗一颗敲，急了，海会替你检查。船主等了三天，第四天出海遇上风浪，别人的船漏了水，只有他的船稳稳回了港。他回来给老人带了一壶酒，说，慢，原来是另一种快。老人笑笑，把酒倒进两个粗碗：海不催人，人也别催海。",
        "一只小麻雀总羡慕大雁能飞过高山。它每天清晨练习飞翔，从屋檐飞到树梢，再从树梢飞到山坡。冬天来了，大雁南飞，小麻雀没有跟去，它留在村里，陪着窗台上的老人过冬，老人每天给它撒一把小米。春天大雁回来，问它后不后悔。小麻雀说，我飞不过高山，但我陪一个人走过了整个冬天，这也是很远的路。",
        "镇上有家小书店，老板是个戴眼镜的姑娘。她在门口放了一张小桌，写着：借书不用押金，还回来时讲一句读后感就行。起初没人敢借，怕讲不好。后来一个卖菜的大叔借了本诗集，还书时说，诗里写月亮，我想起我娘。姑娘把这句话记在本子上。几年后，本子记满了三百多句，书店成了镇上最暖和的地方，冬天大家都爱去坐坐，不买书也行。",
        "山里有个采药人，背着竹篓走遍了所有山头，却始终找不到传说中能治百病的草。有一天他摔伤了腿，被一个放羊的孩子扶回家，孩子用最普通的艾草给他敷伤口，几天就好了。采药人问孩子这草在哪采的，孩子指了指自家门前。采药人忽然明白，他找了半辈子的宝贝，原来一直长在最寻常的地方，只是他走得太远，忘了低头看脚边。",
        "河边住着一对老夫妻，丈夫每天清晨去钓鱼，妻子在岸边织网。有一天丈夫钓到一条很大的鱼，却把它放回了河里。妻子问为什么，他说，这条鱼肚子鼓鼓的，是要做母亲的了。妻子笑着把网收起来，说，那今天我们吃青菜。多年以后，河里的鱼越来越多，村里人都说，是老夫妻把福气放回了水里，水又把福气送了回来。",
        "小城里有个钟表匠，修了一辈子钟。他有个习惯，每修好一块表，就在表盖内侧刻一个小小的点。徒弟问为什么，他说，表走得准不准，时间会知道；我刻个点，是提醒自己，这块表的主人把日子交给我过一次。后来徒弟也成了钟表匠，他刻的点比师父还小，因为他说，日子是别人的，手艺要轻一点。",
        "草原上有匹小马，总觉得自己跑得不够快。它追风，追云，追落日，累得躺在草地上。老马走过来说，你看那条河，它从不着急，却流过了整片草原。小马站起来，慢慢地走，第一次看清了路边的花，听见了远处的歌。从那以后它还是跑，但它知道了，跑是为了去远方，不是为了逃离脚下。",
        "巷子深处有个做灯笼的老人，每年元宵都做一盏最大的灯，挂在巷口，写着平安二字。有一年他病了，巷子里的孩子们凑钱买纸买竹篾，照着他教的样子做了一盏，歪歪扭扭，却亮了一整夜。老人拄着拐杖站在灯下看了很久，说，今年这盏，是我这辈子见过最好看的。灯的光落在每个人的脸上，巷子比往年都亮。",
        "有个年轻人背着行囊去远方，临行前母亲往他包里塞了三个馒头，说路上吃。他走过很多城市，吃过很多好吃的，却始终留着最后一个馒头，舍不得吃。多年后他回到家，母亲已经白发苍苍，他把馒头拿出来，早就硬得像石头。母亲却笑了，说，傻孩子，馒头是让你吃的，不是让你留的；你人回来，就比什么都强。那天晚上，他吃到了热腾腾的新馒头，眼泪掉进碗里。"
    };

    // ---------- 3 游戏小互动 ----------
    static void startGuess(MainActivity a){
        int target=1+RND.nextInt(100);
        a.sp.edit().putString("lane3_game","guess").putInt("lane3_guess_target",target)
            .putInt("lane3_guess_tries",0).apply();
        a.reply("好，先生，猜数字开局。我心里想了一个一到一百的整数，您报个数，我告诉您大了还是小了。说「退出游戏」随时停。");
    }
    static boolean guessTurn(MainActivity a,String t){
        // 只接纯报数（50 / 我猜50 / 五十），别把正常聊天里的数字吞成猜测
        if(!t.matches("(我猜|猜)?\\s*[0-9]{1,3}\\s*(吧|吗)?[。！？!?]?")
                && !t.matches("(我猜|猜)?\\s*[一二两三四五六七八九十百]+\\s*(吧|吗)?[。！？!?]?")) return false;
        Integer n=parseNum(t); if(n==null) return false;
        int target=a.sp.getInt("lane3_guess_target",-1);
        if(target<0){ startGuess(a); return true; }
        if(n<1||n>100){ a.reply("先生，范围是一到一百，您报的 "+n+" 出界了，这次不算次数，再来。"); return true; }
        int tries=a.sp.getInt("lane3_guess_tries",0)+1;
        a.sp.edit().putInt("lane3_guess_tries",tries).apply();
        if(n==target){
            int best=a.sp.getInt("lane3_guess_best",0);
            boolean record=best==0||tries<best;
            if(record) a.sp.edit().putInt("lane3_guess_best",tries).apply();
            clearGame(a);
            a.reply("猜中了，先生！就是 "+target+"，您用了 "+tries+" 次。"+(record?"这是您的最好成绩。":"您的最好成绩是 "+best+" 次。")+"再来一局就说「猜数字」。");
        }else if(n<target) a.reply(n+" 小了，先生，再往大猜。第 "+tries+" 次了。");
        else a.reply(n+" 大了，先生，再往小猜。第 "+tries+" 次了。");
        return true;
    }
    static Integer parseNum(String t){
        String d=t.replaceAll("[^0-9]","");
        if(!d.isEmpty()&&d.length()<=3){ try{ return Integer.parseInt(d); }catch(Exception e){} }
        String s=t.replaceAll("[^一二三四五六七八九十百两]","");
        if(s.isEmpty()) return null;
        if(s.equals("一百")||s.equals("百")) return 100;
        int[] map={0,0,0,0,0,0,0,0,0,0};
        String cn="零一二三四五六七八九";
        int shi=s.indexOf('十');
        if(shi>=0){
            if(s.indexOf('十',shi+1)>=0) return null;
            int tens=shi==0?1:cn.indexOf(s.charAt(shi-1));
            if(tens<=0) return null;
            int ones=0;
            if(shi+1<s.length()){ ones=cn.indexOf(s.charAt(shi+1)); if(ones<=0) return null; }
            if(shi>1||s.length()-shi>2) return null;
            return tens*10+ones;
        }
        if(s.length()==1){ int v=cn.indexOf(s.charAt(0)); if(s.charAt(0)=='两') v=2; return v>0?v:null; }
        return null;
    }

    static void startIdiom(MainActivity a){
        String first=null;
        for(int k=0;k<50&&first==null;k++){
            String cand=IDIOMS[RND.nextInt(IDIOMS.length)];
            if(findIdiomWithUsed(cand.charAt(3),cand)!=null) first=cand;
        }
        if(first==null) first=IDIOMS[0];
        a.sp.edit().putString("lane3_game","idiom").putString("lane3_idiom_last",first)
            .putString("lane3_idiom_used",first).putInt("lane3_idiom_round",0).apply();
        a.reply("成语接龙开局，先生。我先出："+first+"。请接「"+first.charAt(3)+"」字开头的成语，说「提示」我给您支招，说「退出游戏」停。");
    }
    static boolean idiomTurn(MainActivity a,String t){
        String last=a.sp.getString("lane3_idiom_last","");
        if(last.isEmpty()) return false;
        if(t.contains("提示")){
            String hint=findIdiom(a,last.charAt(3));
            a.reply(hint!=null?("先生，给您一个："+hint+"。您照着念，或者换一个也行。")
                :"先生，我词库里也接不上「"+last.charAt(3)+"」了，这一局算您赢。说「成语接龙」再开一局。");
            if(hint==null) clearGame(a);
            return true; }
        if(t.contains("认输")){
            int round0=a.sp.getInt("lane3_idiom_round",0);
            clearGame(a);
            a.reply("好，先生，这局到这里，您连对了 "+round0+" 轮。想再来就说「成语接龙」。");
            return true; }
        if(t.contains("换一个")||t.contains("换个")){
            startIdiom(a); return true; }
        String w=t.replaceAll("[^\\u4e00-\\u9fa5]","");
        if(w.length()!=4) return false;
        // 四字闲聊（今天天气）不劫持：只有首字对上、或确实是词库成语才当接龙
        boolean inLib0=false; for(String x:IDIOMS) if(x.equals(w)){ inLib0=true; break; }
        if(w.charAt(0)!=last.charAt(3)&&!inLib0) return false;
        if(w.charAt(0)!=last.charAt(3)){
            a.reply("先生，要接「"+last.charAt(3)+"」字开头的，您说的「"+w+"」是「"+w.charAt(0)+"」字开头，再想想。");
            return true; }
        String used=a.sp.getString("lane3_idiom_used","");
        if((","+used+",").contains(","+w+",")){
            a.reply("先生，「"+w+"」这一局用过了，换一个。"); return true; }
        boolean inLib=false; for(String x:IDIOMS) if(x.equals(w)){ inLib=true; break; }
        int round=a.sp.getInt("lane3_idiom_round",0)+1;
        used=used.isEmpty()?w:used+","+w;
        String mine=findIdiomWithUsed(w.charAt(3),used);
        if(mine==null){
            int wins=a.sp.getInt("lane3_idiom_wins",0)+1;
            a.sp.edit().putInt("lane3_idiom_wins",wins).apply(); clearGame(a);
            a.reply("先生好本事，「"+w+"」之后我接不上「"+w.charAt(3)+"」字了，这一局您赢了，连对 "+round+" 轮。累计胜局 "+wins+"。再来就说「成语接龙」。");
            return true; }
        a.sp.edit().putString("lane3_idiom_last",mine).putString("lane3_idiom_used",used+","+mine)
            .putInt("lane3_idiom_round",round).apply();
        a.reply((inLib?"接得好，先生。":"首尾对上了，先生，这个词我词库里没收录，但算您过。")
            +"我接："+mine+"。请接「"+mine.charAt(3)+"」字。已经连对 "+round+" 轮了。");
        return true;
    }
    static String findIdiom(MainActivity a,char head){
        return findIdiomWithUsed(head,a.sp.getString("lane3_idiom_used",""));
    }
    static String findIdiomWithUsed(char head,String used){
        ArrayList<String> cand=new ArrayList<>();
        for(String x:IDIOMS) if(x.charAt(0)==head&&!(","+used+",").contains(","+x+",")) cand.add(x);
        if(cand.isEmpty()) return null;
        return cand.get(RND.nextInt(cand.size()));
    }

    static void startRps(MainActivity a){
        a.sp.edit().putString("lane3_game","rps").apply();
        a.reply("石头剪刀布，先生。您出拳吧，说石头、剪刀或者布。");
    }
    static boolean rpsTurn(MainActivity a,String t){
        if(t.length()>8&&!t.contains("我出")&&!t.startsWith("出")) return false;
        int user=-1; String un="";
        if(t.contains("石头")){ user=0; un="石头"; }
        else if(t.contains("剪刀")){ user=1; un="剪刀"; }
        else if(t.contains("布")){ user=2; un="布"; }
        if(user<0) return false;
        String[] names={"石头","剪刀","布"};
        int mine=RND.nextInt(3);
        int win=a.sp.getInt("lane3_rps_win",0), lose=a.sp.getInt("lane3_rps_lose",0), draw=a.sp.getInt("lane3_rps_draw",0);
        String res;
        if(user==mine){ draw++; res="平局，先生，再来？"; }
        else if((user==0&&mine==1)||(user==1&&mine==2)||(user==2&&mine==0)){ win++; res="您赢了，先生，好拳法。"; }
        else { lose++; res="这一局我赢了，先生，不服再来。"; }
        a.sp.edit().putInt("lane3_rps_win",win).putInt("lane3_rps_lose",lose).putInt("lane3_rps_draw",draw).apply();
        a.reply("您出"+un+"，我出"+names[mine]+"。"+res+"战绩：您胜 "+win+"，负 "+lose+"，平 "+draw+"。继续出拳，或者说「退出游戏」。");
        return true;
    }

    static void dice(MainActivity a,String t){
        int count=1;
        java.util.regex.Matcher dm=java.util.regex.Pattern
            .compile("([0-9]|[一二两三四五六])\\s*(颗|个|粒)?骰子").matcher(t);
        if(dm.find()){
            String g=dm.group(1);
            count=g.equals("两")?2:g.matches("[0-9]")?Integer.parseInt(g)
                :"一二三四五六".indexOf(g)+1;
            count=Math.max(1,Math.min(6,count));
        } else if(t.contains("双")) count=2;
        if(count==1){ a.reply("先生，骰子掷出 "+(1+RND.nextInt(6))+" 点。"); return; }
        StringBuilder sb=new StringBuilder(); int sum=0;
        for(int i=0;i<count;i++){ int x=1+RND.nextInt(6); sum+=x;
            if(i>0) sb.append("、"); sb.append(x); }
        a.reply("先生，"+count+"颗骰子掷出 "+sb+"，合计 "+sum+" 点。");
    }
    static void coin(MainActivity a){
        a.reply("先生，硬币落下，是"+(RND.nextBoolean()?"正面":"反面")+"。");
    }
    static final String[] LOTS={
        "上上签：云开雾散见青天，先生今日诸事顺遂，放手去做。",
        "上签：春风得意马蹄疾，先生近期有好消息，留意身边人的一句话。",
        "上签：守得云开见月明，先生坚持的事正在靠近结果，别松劲。",
        "中上签：山重水复疑无路，先生换个角度，路就在脚边。",
        "中签：平平淡淡才是真，先生今日宜稳不宜急，喝杯热茶再决定。",
        "中签：欲速则不达，先生把大事拆成小步，一步一步来。",
        "中签：退一步海阔天空，先生今日少争一句，多得一分清净。",
        "中下签：风雨欲来先修屋，先生检查一下手头的事，补好小漏洞。",
        "下签：乌云遮月暂无光，先生今日宜休息，重要的决定明天再说。",
        "上上签：金榜题名正当时，先生付出的努力会被看见，继续。",
        "上签：贵人就在身边，先生开口求助，不丢人，是智慧。",
        "中上签：柳暗花明又一村，先生绕个弯，风景反而更好。"
    };
    static void lot(MainActivity a){
        a.reply("先生，签已抽好。"+LOTS[RND.nextInt(LOTS.length)]+"（仅供娱乐，日子还是您说了算。）");
    }

    static final String[] IDIOMS={
        "一心一意","意气风发","发奋图强","强词夺理","理直气壮","壮志凌云","云淡风轻","轻而易举","举一反三","三心二意",
        "意犹未尽","尽心尽力","力挽狂澜","波澜壮阔","阔步向前","前程似锦","锦上添花","花好月圆","圆满成功","功成名就",
        "就事论事","事半功倍","倍道兼行","行云流水","水到渠成","成竹在胸","胸有成竹","竹报平安","安居乐业","业精于勤",
        "勤能补拙","心想事成","成千上万","万众一心","心花怒放","放虎归山","山清水秀","秀外慧中","中流砥柱","天长地久",
        "久负盛名","名副其实","实事求是","风调雨顺","顺水推舟","舟车劳顿","日新月异","异想天开","开天辟地","地大物博",
        "博大精深","深思熟虑","龙马精神","神采奕奕","虎虎生威","威风凛凛","马到成功","功德无量","量力而行","行之有效",
        "金玉满堂","堂堂正正","正大光明","明察秋毫","玉树临风","风华正茂","春暖花开","开门见山","山高水长","长治久安",
        "安然无恙","秋高气爽","爽心悦目","目不转睛","人山人海","海阔天空","空前绝后","后继有人","人才济济","大显身手",
        "手到擒来","来日方长","长驱直入","入木三分","分秒必争","争分夺秒","学无止境","勤学苦练","温故知新","新陈代谢",
        "持之以恒","锲而不舍","舍己为人","为人师表","表里如一","一鸣惊人","惊天动地","地久天长","长年累月","月明星稀",
        "水滴石穿","穿针引线","愚公移山","山盟海誓","精益求精","精打细算","算无遗策","全力以赴","赴汤蹈火","火树银花",
        "花团锦簇","众志成城","同心协力","力争上游","游刃有余","余音绕梁","光明磊落","落花流水","水落石出","出类拔萃",
        "光明正大","大公无私","言而有信","信口开河","河清海晏","诚心诚意","意在言外","外强中干","和颜悦色","五颜六色",
        "团结一致","专心致志","志同道合","合情合理","理所当然","自然而然","自强不息","息息相关","关怀备至","至高无上",
        "上行下效","上善若水","厚德载物","物华天宝","宝刀未老","老当益壮","宁静致远","远走高飞","飞黄腾达","达官贵人",
        "人杰地灵","灵机一动","动人心弦","弦外之音","音容笑貌","貌合神离","离心离德","德高望重","脚踏实地","地灵人杰",
        "仰望星空","空谷幽兰","兰心蕙质","追逐梦想","想方设法","无法无天","勇往直前","锦绣前程","百折不挠","坚韧不拔",
        "拔苗助长","长话短说","说一不二","二话不说","不忘初心","心旷神怡","怡然自得","得心应手","手舞足蹈","乘风破浪",
        "浪子回头","头头是道","道听途说","说三道四","四面八方","方兴未艾","披荆斩棘","风雨同舟","同舟共济","济济一堂",
        "众星捧月","月下老人","人定胜天","天道酬勤","勤勤恳恳","星辰大海","海纳百川","川流不息","息事宁人","人声鼎沸",
        "山川锦绣","前途无量","量体裁衣","衣锦还乡","归心似箭","万马奔腾","腾云驾雾","雾里看花","花前月下","下笔有神",
        "神清气爽","龙腾虎跃","跃跃欲试","凤毛麟角","鹤立鸡群","群策群力","力大无穷","穷则思变","变幻莫测","鹏程万里",
        "里应外合","合二为一","一帆风顺","顺理成章","扶摇直上","上天入地","地覆天翻","翻天覆地","气吞山河","江山如画",
        "画龙点睛","点石成金","金光闪闪","闪闪发光","光芒万丈","熠熠生辉","璀璨夺目","目瞪口呆","呆若木鸡","鸡飞狗跳",
        "流光溢彩","五彩缤纷","绚丽多彩","美不胜收","收放自如","如鱼得水","水天一色","天高云淡","淡泊明志","志存高远",
        "远见卓识","海市蜃楼","亭台楼阁","古色古香","香气扑鼻","书香门第","文质彬彬","彬彬有礼","礼贤下士","士气高昂",
        "昂首挺胸","胸怀大志","志在四方","方方正正","正气凛然","浩然正气","气宇轩昂","英姿飒爽","风度翩翩","翩翩起舞",
        "舞文弄墨","墨守成规","规规矩矩","温文尔雅","雅俗共赏","赏心悦目","目不暇接","接二连三","三番五次","谈笑风生",
        "生龙活虎","虎背熊腰","腰缠万贯","妙语连珠","珠联璧合","合家欢乐","乐在其中","中规中矩","出口成章","下笔成文",
        "文思泉涌","才高八斗","斗志昂扬","扬眉吐气","气势磅礴","学富五车","车水马龙","龙飞凤舞","博学多才","才华横溢",
        "满腹经纶","经天纬地","小巧玲珑","花开富贵","同心同德","德才兼备","备受瞩目","目空一切","千方百计","计上心来"
    };

    // ---------- 4 HUD 壁纸生成 ----------
    static final String[] COLOR_NAMES={"红色系","青色系","金色系","紫色系"};
    static final int[] COLOR_MAIN={0xFFFF4D5E,0xFF22D3EE,0xFFF5C542,0xFFA78BFA};
    static final int[] COLOR_DEEP={0xFF1A0508,0xFF02141C,0xFF1A1204,0xFF120826};
    static int colorOf(String t){
        if(t.contains("红")) return 0;
        if(t.contains("青")||t.contains("蓝")) return 1;
        if(t.contains("金")||t.contains("黄")) return 2;
        if(t.contains("紫")) return 3;
        return -1;
    }
    static void colorMenu(final MainActivity a){
        a.hudShow(a.hud("生成壁纸 · 选色系，先生")
            .setAdapter(a.hudAdapter(COLOR_NAMES),(d,w)->showWallpaper(a,w)));
    }
    static void showWallpaper(final MainActivity a,final int color){
        lastColor=color;
        final Bitmap bmp=makeWallpaper(a,color,System.nanoTime());
        lastBmp=bmp;
        LinearLayout box=new LinearLayout(a); box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(a.dp(16),a.dp(8),a.dp(16),a.dp(8));
        ImageView iv=new ImageView(a); iv.setImageBitmap(bmp);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER); iv.setAdjustViewBounds(true);
        box.addView(iv,new LinearLayout.LayoutParams(-1,a.dp(430)));
        TextView tip=a.tv("科幻 HUD 风格 · "+COLOR_NAMES[color]+"，先生。保存到相册，或直接设为壁纸。",13,MainActivity.HUD_DIM);
        tip.setGravity(Gravity.CENTER); tip.setPadding(0,a.dp(8),0,a.dp(4)); box.addView(tip);
        LinearLayout row=new LinearLayout(a); row.setGravity(Gravity.CENTER);
        Button bSave=a.btn("保存到相册"), bSet=a.btn("设为壁纸"), bAgain=a.btn("换一张");
        row.addView(bSave); row.addView(bSet); row.addView(bAgain); box.addView(row);
        final AlertDialog dlg=a.hudShow(a.hud("壁纸预览").setView(box).setNegativeButton("关闭",null),0.92f,-2);
        bSave.setOnClickListener(v->{ String r=saveToAlbum(a,bmp);
            a.append("景兆",r); Toast.makeText(a,r,Toast.LENGTH_LONG).show(); });
        bSet.setOnClickListener(v->{ String r=setWallpaper(a,bmp);
            a.append("景兆",r); a.speak(r); Toast.makeText(a,r,Toast.LENGTH_LONG).show(); });
        bAgain.setOnClickListener(v->{ dlg.dismiss();
            if(lastBmp==bmp){ lastBmp=null; bmp.recycle(); }
            showWallpaper(a,color); });
    }
    static Bitmap makeWallpaper(MainActivity a,int color,long seed){
        int W=1080,H=2400, main=COLOR_MAIN[color], deep=COLOR_DEEP[color];
        Bitmap bmp=Bitmap.createBitmap(W,H,Bitmap.Config.ARGB_8888);
        Canvas cv=new Canvas(bmp); Random rnd=new Random(seed);
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        // 渐变底 + 中心辉光
        p.setShader(new LinearGradient(0,0,0,H,new int[]{deep,0xFF050505,deep},new float[]{0f,0.55f,1f},Shader.TileMode.CLAMP));
        cv.drawRect(0,0,W,H,p); p.setShader(null);
        float cx=W/2f, cy=H*0.42f;
        p.setShader(new RadialGradient(cx,cy,W*0.75f,
            new int[]{withAlpha(main,70),withAlpha(main,0)},null,Shader.TileMode.CLAMP));
        cv.drawCircle(cx,cy,W*0.75f,p); p.setShader(null);
        // 细网格
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1); p.setColor(withAlpha(main,26));
        for(int x=0;x<=W;x+=90) cv.drawLine(x,0,x,H,p);
        for(int y=0;y<=H;y+=90) cv.drawLine(0,y,W,y,p);
        // 粒子星尘
        p.setStyle(Paint.Style.FILL);
        for(int i=0;i<260;i++){ float x=rnd.nextFloat()*W, y=rnd.nextFloat()*H;
            p.setColor(rnd.nextBoolean()?withAlpha(0xFFFFFFFF,40+rnd.nextInt(160)):withAlpha(main,60+rnd.nextInt(170)));
            cv.drawCircle(x,y,1+rnd.nextFloat()*2.6f,p); }
        // HUD 同心环 + 弧段
        p.setStyle(Paint.Style.STROKE);
        float R=W*0.36f;
        for(int i=0;i<5;i++){ float r=R-i*34;
            p.setColor(withAlpha(main,235-i*38)); p.setStrokeWidth(6-i);
            float start=rnd.nextFloat()*360;
            cv.drawArc(new RectF(cx-r,cy-r,cx+r,cy+r),start,200+rnd.nextFloat()*120,false,p);
            cv.drawArc(new RectF(cx-r,cy-r,cx+r,cy+r),start+230,60+rnd.nextFloat()*50,false,p); }
        // 刻度圈
        p.setColor(withAlpha(main,150)); p.setStrokeWidth(3);
        for(int i=0;i<72;i++){ double ang=i*Math.PI/36; float r1=R+26, r2=R+(i%6==0?58:40);
            cv.drawLine(cx+(float)Math.cos(ang)*r1,cy+(float)Math.sin(ang)*r1,
                        cx+(float)Math.cos(ang)*r2,cy+(float)Math.sin(ang)*r2,p); }
        // 环上光点
        p.setStyle(Paint.Style.FILL); p.setColor(main);
        for(int i=0;i<36;i++){ double ang=rnd.nextFloat()*Math.PI*2; float r=R*0.62f+(float)Math.sin(i)*8;
            p.setAlpha(120+rnd.nextInt(120));
            cv.drawCircle(cx+(float)Math.cos(ang)*r,cy+(float)Math.sin(ang)*r,3.2f,p); }
        p.setAlpha(255);
        // 四角框
        p.setStyle(Paint.Style.STROKE); p.setColor(withAlpha(main,200)); p.setStrokeWidth(5);
        int m=56,len=110;
        cv.drawLine(m,m+len,m,m,p); cv.drawLine(m,m,m+len,m,p);
        cv.drawLine(W-m-len,m,W-m,m,p); cv.drawLine(W-m,m,W-m,m+len,p);
        cv.drawLine(m,H-m-len,m,H-m,p); cv.drawLine(m,H-m,m+len,H-m,p);
        cv.drawLine(W-m-len,H-m,W-m,H-m,p); cv.drawLine(W-m,H-m-len,W-m,H-m,p);
        // 文字: 景兆 + 先生称呼
        p.setStyle(Paint.Style.FILL); p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(Typeface.create(Typeface.DEFAULT,Typeface.BOLD));
        p.setColor(0xFFE8F6FF); p.setTextSize(118);
        cv.drawText("景 兆",cx,cy-6,p);
        p.setTypeface(Typeface.DEFAULT); p.setColor(main); p.setTextSize(40);
        cv.drawText("H E R M E S",cx,cy+64,p);
        int hour=Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        String greet=hour<6?"夜深了，先生，早点休息":hour<11?"早上好，先生，今日顺遂":
            hour<14?"中午好，先生，记得用饭":hour<18?"下午好，先生，状态正佳":
            hour<23?"晚上好，先生，今天辛苦了":"夜深了，先生，早点休息";
        p.setColor(0xFFE8F6FF); p.setTextSize(52);
        cv.drawText(greet,cx,H*0.72f,p);
        p.setColor(withAlpha(main,220)); p.setStrokeWidth(3); p.setStyle(Paint.Style.STROKE);
        cv.drawLine(cx-180,H*0.72f+44,cx+180,H*0.72f+44,p);
        p.setStyle(Paint.Style.FILL); p.setColor(withAlpha(0xFFDCEEF7,200)); p.setTextSize(36);
        String date=new SimpleDateFormat("yyyy年MM月dd日 EEEE",Locale.CHINA).format(new Date());
        cv.drawText(date,cx,H*0.72f+118,p);
        p.setTextSize(32); p.setColor(withAlpha(main,180));
        cv.drawText("景兆 · 陪在先生身边",cx,H-120,p);
        return bmp;
    }
    static int withAlpha(int color,int alpha){
        return (Math.max(0,Math.min(255,alpha))<<24)|(color&0x00FFFFFF);
    }
    static String saveToAlbum(MainActivity a,Bitmap bmp){
        try{
            String name="jingzhao_"+new SimpleDateFormat("yyyyMMdd_HHmmss",Locale.CHINA).format(new Date())+".jpg";
            ContentValues cv=new ContentValues();
            cv.put(MediaStore.Images.Media.DISPLAY_NAME,name);
            cv.put(MediaStore.Images.Media.MIME_TYPE,"image/jpeg");
            android.net.Uri uri;
            if(Build.VERSION.SDK_INT>=29){
                cv.put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/景兆");
                cv.put(MediaStore.Images.Media.IS_PENDING,1);
                uri=a.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,cv);
                if(uri==null) return "先生，相册没收下这张图，稍后再试。";
                OutputStream out=a.getContentResolver().openOutputStream(uri);
                if(out==null||!bmp.compress(Bitmap.CompressFormat.JPEG,92,out)){
                    if(out!=null) out.close();
                    try{a.getContentResolver().delete(uri,null,null);}catch(Exception ignored){}
                    return "先生，壁纸写入相册失败，稍后再试。";
                }
                out.close();
                cv.clear(); cv.put(MediaStore.Images.Media.IS_PENDING,0);
                a.getContentResolver().update(uri,cv,null,null);
            }else{
                uri=a.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,cv);
                if(uri==null) return "先生，相册没收下这张图，可能需要存储权限。";
                OutputStream out=a.getContentResolver().openOutputStream(uri);
                if(out==null||!bmp.compress(Bitmap.CompressFormat.JPEG,92,out)){
                    if(out!=null) out.close();
                    return "先生，壁纸写入相册失败，可能需要存储权限。";
                }
                out.close();
            }
            return "壁纸已保存到相册，先生，在「景兆」相册里，文件名 "+name+"。";
        }catch(Exception e){ return "先生，保存失败"
            +(e.getMessage()==null?"，稍后再试。":"："+e.getMessage()+"。"); }
    }
    static String setWallpaper(MainActivity a,Bitmap bmp){
        try{
            WallpaperManager wm=WallpaperManager.getInstance(a);
            if(Build.VERSION.SDK_INT>=24) wm.setBitmap(bmp,null,true,WallpaperManager.FLAG_SYSTEM);
            else wm.setBitmap(bmp);
            return "壁纸设好了，先生。回到桌面就能看见。";
        }catch(SecurityException e){
            return "先生，系统没给设置壁纸的权限。您可以先保存到相册，再从相册里设为壁纸。";
        }catch(Exception e){ return "先生，壁纸没设上："+e.getMessage()+"。先保存到相册再手动设置也行。"; }
    }
}
