package xyz.p20081021.memsentinel;

/**
 * 内置先验分类表。
 *
 * 作用：在用户还没有足够使用数据时，先给一个合理起点。
 * 一旦某个应用的行为数据足够（打开次数 >= LEARN_CNT），先验自动失效，
 * 完全交给实际行为判定 —— 名单是拐杖，不是枷锁。
 *
 * 只影响「策略判定门槛」，不影响打分公式本身。
 */
public class Priori {

    public static final int UNKNOWN = 0;
    public static final int SOCIAL  = 1;   // 社交通讯：保活收益高
    public static final int MEDIA   = 2;   // 音视频：后台可能在放声音
    public static final int TOOL    = 3;   // 工具查询：不需要保活
    public static final int ENT     = 4;   // 电商/生活/资讯：不需要保活
    public static final int OFFICE  = 5;   // 办公协作：频繁切出切回，保活收益最高
    public static final int NAVI    = 6;   // 导航出行：后台持续定位，禁止冻结

    /** 打开次数达到这个数，先验让位于实际行为 */
    public static final int LEARN_CNT = 12;

    static final String[] SOCIAL_PKGS = {
            "com.tencent.mm",              // 微信
            "com.tencent.mobileqq",        // QQ
            "org.telegram.messenger",
            "com.whatsapp",
            "com.facebook.orca",
            "com.facebook.katana",
            "com.instagram.android",
            "com.sina.weibo",              // 微博
            "com.xingin.xhs",              // 小红书
            "com.immomo.momo",             // 陌陌
            "cn.soulapp.android",          // Soul
            "com.qzone",                   // QQ 空间
            "com.baidu.tieba",             // 贴吧
            "com.discord",
            "jp.naver.line.android",
            "org.thoughtcrime.securesms",  // Signal
            "com.twitter.android",
    };

    /** 办公协作：要不停切出去看别的东西再切回来，这类最该保活。 */
    static final String[] OFFICE_PKGS = {
            "com.alibaba.android.rimet",   // 钉钉
            "com.ss.android.lark",         // 飞书
            "com.tencent.wework",          // 企业微信
            "com.tencent.tim",             // TIM
            "com.tencent.wemeet.app",      // 腾讯会议
            "us.zoom.videomeetings",       // Zoom
            "cn.wps.moffice",              // WPS
            "com.kingsoft.moffice",        // WPS 专业版
            "com.microsoft.office",        // Office 全家桶
            "com.google.android.gm",       // Gmail
            "com.tencent.androidqqmail",   // QQ 邮箱
            "com.netease.mailmaster",      // 网易邮箱大师
            "com.shimo.doc",               // 石墨文档
            "com.tencent.docs",            // 腾讯文档
            "com.yuque.mobile",            // 语雀
            "notion.id",                   // Notion
            "com.yinxiang",                // 印象笔记
            "com.baidu.netdisk",           // 百度网盘
            "com.alicloud.databox",        // 阿里云盘
            "com.github.android",
            "com.atlassian.android.jira.core",
    };

    static final String[] MEDIA_PKGS = {
            "tv.danmaku.bili",             // 哔哩哔哩
            "com.ss.android.ugc.aweme",    // 抖音
            "com.ss.android.ugc.aweme.lite",// 抖音极速版
            "com.smile.gifmaker",          // 快手
            "com.kuaishou.nebula",         // 快手极速版
            "com.ss.android.article.video",// 西瓜视频
            "com.netease.cloudmusic",      // 网易云音乐
            "com.tencent.qqmusic",         // QQ音乐
            "com.kugou.android",           // 酷狗
            "com.ximalaya.ting.android",   // 喜马拉雅
            "com.luna.music",              // 汽水音乐
            "com.spotify.music",
            "com.google.android.youtube",
            "com.tencent.qqlive",          // 腾讯视频
            "com.qiyi.video",              // 爱奇艺
            "com.youku.phone",             // 优酷
            "com.hunantv.imgo.activity",   // 芒果
            "com.duowan.kiwi",             // 虎牙
            "tv.douyu.pad",                // 斗鱼
            "com.bilibili.comic",          // 哔哩哔哩漫画
            "com.ss.android.article.lite", // 头条极速版
    };

    static final String[] TOOL_PKGS = {
            "moe.shizuku.privileged.api",  // Shizuku
            "flar2.devcheck",              // DevCheck
            "com.topjohnwu.magisk",        // Magisk
            "me.weishu.kernelsu",          // KernelSU
            "com.termux",                  // Termux
            "com.omarea.vtools",           // Scene
            "eu.chainfire.supersu",
            "com.estrongs.android.pop",    // ES 文件浏览器
            "com.tencent.android.qqdownloader", // 应用宝
            "com.qihoo.appstore",          // 360 助手
            "com.UCMobile",                // UC 浏览器
            "com.android.chrome",
            "com.microsoft.emmx",          // Edge
            "org.mozilla.firefox",
            "bin.mt.plus",                 // MT 管理器
            "com.finalwire.aida64",        // AIDA64
            "com.cpuid.cpu_z",             // CPU-Z
            "com.digibites.accubattery",   // AccuBattery
            "eu.thedarken.sdm",            // SD Maid
            "org.lsposed.manager",         // LSPosed
            "com.tsng.hidemyapplist",      // HMA
            "com.intsig.camscanner",       // 扫描全能王
            "com.adobe.reader",
    };

    static final String[] ENT_PKGS = {
            "com.taobao.taobao",
            "com.tmall.wireless",
            "com.jingdong.app.mall",
            "com.xunmeng.pinduoduo",
            "com.taobao.idlefish",         // 闲鱼
            "com.achievo.vipshop",         // 唯品会
            "com.sankuai.meituan",         // 美团
            "me.ele",                      // 饿了么
            "com.dianping.v1",             // 大众点评
            "ctrip.android.view",          // 携程
            "com.taobao.trip",             // 飞猪
            "com.MobileTicket",            // 12306
            "com.zhihu.android",
            "com.ss.android.article.news", // 今日头条
            "com.netease.newsreader.activity",
            "com.eg.android.AlipayGphone", // 支付宝
            "com.unionpay",                // 云闪付
            "com.icbc",                    // 工行
            "com.chinamworld.main",        // 建行
            "cmb.pb",                      // 招行
            "com.android.bankabc",         // 农行
            "com.sdu.didi.psnger",         // 滴滴
    };

    /** 导航：后台要持续定位和语音播报，冻了整个导航就断。 */
    static final String[] NAVI_PKGS = {
            "com.autonavi.minimap",        // 高德
            "com.baidu.BaiduMap",          // 百度地图
            "com.tencent.map",             // 腾讯地图
            "com.google.android.apps.maps",
            "com.baidu.carlife",
    };

    public static int category(String pkg) {
        if (pkg == null || pkg.length() == 0) return UNKNOWN;
        if (hit(OFFICE_PKGS, pkg)) return OFFICE;
        if (hit(SOCIAL_PKGS, pkg)) return SOCIAL;
        if (hit(MEDIA_PKGS, pkg)) return MEDIA;
        if (hit(NAVI_PKGS, pkg)) return NAVI;
        if (hit(TOOL_PKGS, pkg)) return TOOL;
        if (hit(ENT_PKGS, pkg)) return ENT;
        return UNKNOWN;
    }

    static boolean hit(String[] table, String pkg) {
        for (String p : table) {
            if (pkg.equals(p) || pkg.startsWith(p + ".")) return true;
        }
        return false;
    }

    public static String name(int cat) {
        switch (cat) {
            case SOCIAL: return "社交通讯";
            case MEDIA:  return "音视频";
            case TOOL:   return "工具";
            case ENT:    return "电商/生活";
            case OFFICE: return "办公协作";
            case NAVI:   return "导航出行";
            default:     return "未知";
        }
    }

    /** 后台在出声或定位的，禁止主动冻结。 */
    public static boolean noFreeze(String pkg) {
        int c = category(pkg);
        return c == MEDIA || c == NAVI;
    }
}