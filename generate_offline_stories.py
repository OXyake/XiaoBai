#!/usr/bin/env python3
import os
import subprocess

OUT_DIR = "/root/work/xiaobai-ai/data/stories"
PROMPTS_DIR = "/root/work/xiaobai-ai/data/prompts"
BIN_TTS = "/opt/xiaobai-venv/bin/edge-tts"
VOICE_STORY = "zh-CN-YunxiaNeural"    # 云希：与提示音统一的公子小哥音色
VOICE_PROMPT = "zh-CN-YunxiaNeural"   # 小男孩音色

os.makedirs(OUT_DIR, exist_ok=True)
os.makedirs(PROMPTS_DIR, exist_ok=True)

prompts = {
    "next_song.mp3": "好嘞，马上为你换下一首！",
    "touch_double.mp3": "哎呀，别挠我痒痒肉呀，哈哈！"
}

for fname, text in prompts.items():
    out_path = os.path.join(PROMPTS_DIR, fname)
    if not os.path.exists(out_path):
        print(f"Generating prompt {fname}...")
        subprocess.run([BIN_TTS, "--voice", VOICE_PROMPT, "--text", text, "--write-media", out_path], check=True)

stories = {
    "story_sanzhixiaozhu.mp3": "《三只小猪》。从前，有三只可爱的小猪。老大用稻草盖了一座草房子，老二用木头搭了一座木房子，只有勤劳的老三，花了很多时间和力气，用坚硬的砖头盖了一座结实的砖房子。不久，大灰狼来了。它轻轻一吹，老大的草房子倒了；它用力一撞，老二的木房子塌了。老大老二吓得飞快跑到了老三的砖房子里。大灰狼在外面拼命地吹，使劲地撞，砖房子一动也不动。大灰狼想从烟囱爬进去，老三早早在炉子里烧了一大锅开水。扑通一声，大灰狼掉进热水里，烫得嗷嗷直叫，夹着尾巴逃跑了。三只小猪高兴地抱在一起，再也不怕大灰狼啦！故事讲完咯！",
    "story_guitusaipao.mp3": "《龟兔赛跑》。有一天，骄傲的小兔子笑话小乌龟走路太慢。小乌龟不服气，说：我们来比赛跑步吧！比赛开始了，小兔子像离弦的箭一样飞快地跑在前面，一眨眼就把小乌龟远远落在了后面。小兔子心想，乌龟爬得那么慢，我先在树下睡个大懒觉，也能轻轻松松赢它！于是小兔子躺在树荫下睡得呼呼响。而小乌龟呢，一步一步坚持不懈地往前爬。不知不觉，太阳快下山了，小乌龟悄悄爬过了小兔子身边，爬到了终点！当小兔子醒来揉揉眼睛一看，小乌龟已经在终点向它挥手欢呼啦！这个故事告诉我们：骄傲使人落后，坚持到底就是胜利哦！",
    "story_xiaohongmao.mp3": "《小红帽》。从前有个可爱的小姑娘，总是戴着一顶红色的天鹅绒帽子，大家都叫她小红帽。有一天，妈妈让小红帽带上刚烤好的蛋糕去森林看望生病的奶奶。妈妈叮嘱她：路上一定要走大路，不要跟陌生人说话。可是小红帽在森林里看到美丽的野花，就走进了小路。狡猾的大灰狼骗小红帽说：森林深处还有更漂亮的花呢。小红帽去采花的时候，大灰狼飞快跑到奶奶家，把奶奶吞进了肚子里，然后穿上奶奶的衣服躺在床上。小红帽来到奶奶家，发现奶奶的耳朵好大，牙齿也好大！大灰狼嗷呜一声扑了上来！就在这时，勇敢的猎人路过窗外，冲进屋子打跑了大灰狼，救出了奶奶和小红帽。从此小红帽再也不敢在路上乱跑啦！",
    "story_wuyasheshui.mp3": "《乌鸦喝水》。炎热的夏天，一只乌鸦在天空中飞了好久，口渴极了，它到处找水喝。忽然，它在树林里看见一个大水瓶，瓶子里有水！乌鸦高兴极了，飞下去把嘴伸进瓶子里，可是瓶口太小，水面又太低，它怎么也喝不着，急得团团转。乌鸦看到旁边有很多小石子，它灵机一动，想出了一个好办法！乌鸦用嘴叼起一颗小石子，丢进了水瓶里；又叼起一颗，丢了进去。石子越丢越多，瓶子里的水渐渐升高了。终于，水漫到了瓶口，聪明的乌鸦痛痛快快地喝了个饱！只要遇到困难肯动脑筋，就一定能想出好办法解决！",
    "story_xiaomaguoghe.mp3": "《小马过河》。小马帮妈妈驮着半袋粮食去磨坊，路上遇到了一条小河。小马不知道河水深不深，问旁边的老牛伯伯。老牛伯伯说：水很浅，刚没过小腿，能趟过去！小马正准备过河，树上的小松鼠急得大叫：千万别过，河水深得很呢，前天我的小伙伴掉下去淹死啦！小马没了主意，跑回家问妈妈。妈妈微笑着对小马说：孩子，光听别人说是不行的，你比牛伯伯矮，比松鼠高，河水是深是浅，你自己试一试就知道啦。小马回到河边，小心翼翼地趟过河，发现河水既不像老牛说的那么浅，也不像松鼠说的那么深，刚好到自己的大腿。小马高高兴兴地把粮食送到了磨坊！"
}

for fname, text in stories.items():
    out_path = os.path.join(OUT_DIR, fname)
    if not os.path.exists(out_path):
        print(f"Generating story {fname}...")
        subprocess.run([BIN_TTS, "--voice", VOICE_STORY, "--text", text, "--write-media", out_path], check=True)
    else:
        print(f"Story already exists: {fname}")

print("\nGenerating completed. Pushing to robot flash...")
subprocess.run(["adb", "-s", "192.168.124.47:5555", "push", f"{PROMPTS_DIR}/.", "/data/local/tmp/prompts/"], check=True)
subprocess.run(["adb", "-s", "192.168.124.47:5555", "shell", "mkdir -p /data/local/tmp/stories"], check=True)
subprocess.run(["adb", "-s", "192.168.124.47:5555", "push", f"{OUT_DIR}/.", "/data/local/tmp/stories/"], check=True)
print("Push to robot flash complete!")
