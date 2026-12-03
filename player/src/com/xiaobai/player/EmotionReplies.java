package com.xiaobai.player;

/** Fixed, offline companion replies; output remains owned by PlayerService. */
public final class EmotionReplies {
    private EmotionReplies() {}
    public static String reply(int face) {
        switch (face) {
            case 135: return "哎呀，听你这么说，小哥心里甜甜的！我会继续加油，陪你开开心心。";
            case 140: return "嘿嘿，不好意思啦，小哥脸都快红了。慢慢来，我陪着你呢。";
            case 106: return "想哭的时候不用忍着，我在这里陪你。要不要跟我说说发生了什么？";
            case 121: return "心情不好也没关系，歇一会儿，喝口水。小哥愿意听你慢慢说。";
            case 118: return "生气的时候先深呼吸，慢慢说出来，我们一起想办法，好不好？";
            case 119: return "哇，小哥眼睛都瞪圆啦！世界上还有好多有趣的事情等着我们发现。";
            case 120: return "小哥也在认真琢磨呢。把不明白的地方告诉我，我们一点一点弄清楚。";
            case 137: return "有一天小鸭子想跟前面的鸭子对齐，就说：对齐鸭，对齐鸭！嘿嘿，好玩吧！";
            case 139: return "哎呀，小哥也挠头啦！先缓一缓，再慢慢聊，我一直在呢。";
            case 141: return "让我认真想一想，你慢慢说，小哥听着呢。";
            default: return "你开心，小哥也开心！把今天的小快乐分享给我吧。";
        }
    }
}
