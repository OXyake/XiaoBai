#!/usr/bin/env python3
"""Reproduce original protocol bugs without editing original production source.
Only Android Base64/Log and WebSocket I/O are fixtures for this before/after probe.
"""
import json
import subprocess
import tempfile
from pathlib import Path
from test_voice import STUBS, HERE, ROOT

HARNESS = '''package com.xiaobai.voice;
import java.lang.reflect.*;
import org.json.*;
public class BeforeHarness {
 public static void main(String[] args)throws Exception {
  XfyunEngine e=new XfyunEngine();
  for(String name:new String[]{"appId","apiKey","apiSecret"}){Field f=XfyunEngine.class.getDeclaredField(name);f.setAccessible(true);f.set(e,"fixture");}
  Field f=XfyunEngine.class.getDeclaredField("configured");f.setAccessible(true);f.setBoolean(e,true);
  com.neovisionaries.ws.client.WebSocket.mode=args[1];
  byte[] pcm=new byte[Integer.parseInt(args[0])];
  String result=e.transcribe(pcm,pcm.length);
  System.out.println(new JSONObject().put("result",result).put("frames",com.neovisionaries.ws.client.WebSocket.frames));
 }
}'''
WS = '''package com.neovisionaries.ws.client;
import org.json.*;
public class WebSocket {
 public static JSONArray frames=new JSONArray();public static String mode;private WebSocketAdapter listener;
 public WebSocket addListener(WebSocketAdapter l){listener=l;return this;}
 public WebSocket connect(){return this;}public WebSocket disconnect(){return this;}
 public WebSocket sendText(String text){try {
  JSONObject f=new JSONObject(text);frames.put(f);
  if(mode.equals("error")) {
    listener.onTextMessage(this,"{\\"code\\":0,\\"data\\":{\\"status\\":1,\\"result\\":{\\"sn\\":0,\\"ws\\":[{\\"cw\\":[{\\"w\\":\\"PARTIAL\\"}]}]}}}");
    listener.onError(this,null);
  } else if(f.getJSONObject("data").getInt("status")==2)
    listener.onTextMessage(this,"{\\"code\\":0,\\"data\\":{\\"status\\":2,\\"result\\":{\\"sn\\":0,\\"ws\\":[{\\"cw\\":[{\\"w\\":\\"BEST\\"},{\\"w\\":\\"ALTERNATIVE\\"}]}]}}}");
 }catch(Exception ex){throw new RuntimeException(ex);}return this;}
}'''

def main():
    out = ROOT / 'releases/voice-asr-fix/tests/before-reproduction.json'
    with tempfile.TemporaryDirectory() as temp:
        work = Path(temp)
        sources = {key: value for key, value in STUBS.items() if key.startswith('android/util/')}
        sources.update({
            'com/neovisionaries/ws/client/WebSocket.java': WS,
            'com/neovisionaries/ws/client/WebSocketAdapter.java': 'package com.neovisionaries.ws.client;public class WebSocketAdapter {public void onTextMessage(WebSocket s,String t){}public void onError(WebSocket s,WebSocketException e){}}',
            'com/neovisionaries/ws/client/WebSocketException.java': 'package com.neovisionaries.ws.client;public class WebSocketException extends Exception {}',
            'com/neovisionaries/ws/client/WebSocketFactory.java': 'package com.neovisionaries.ws.client;public class WebSocketFactory {public void setConnectionTimeout(int n){}public void setSSLSocketFactory(javax.net.ssl.SSLSocketFactory s){}public WebSocket createSocket(String s){return new WebSocket();}}',
            'com/xiaobai/voice/BeforeHarness.java': HARNESS,
        })
        files = []
        for name, text in sources.items():
            path = work / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text)
            files.append(str(path))
        cp = str(HERE / 'lib/android-json-0.0.20131108.vaadin1.jar')
        before = ROOT / 'releases/voice-asr-fix/before/src/com/xiaobai/voice'
        subprocess.run(['javac', '-cp', cp, '-d', temp, *files, str(before/'XfyunEngine.java'), str(before/'VoiceTls.java')], check=True)
        results = []
        for size, mode in [(1000, 'normal'), (4000, 'normal'), (1280, 'error')]:
            p = subprocess.run(['java', '-cp', temp + ':' + cp, 'com.xiaobai.voice.BeforeHarness', str(size), mode], capture_output=True, text=True, check=True)
            record = json.loads(p.stdout)
            record['input_bytes'] = size
            record['mode'] = mode
            record['statuses'] = [x['data']['status'] for x in record['frames']]
            results.append(record)
        assert results[0]['statuses'] == [2]
        assert results[1]['statuses'] == [0, 0, 0, 2]
        assert results[1]['result'] == 'BESTALTERNATIVE'
        assert results[2]['result'] == 'PARTIAL'
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(json.dumps(results, indent=2) + '\n')
        print('REPRODUCED: missing first frame, repeated status=0, alternatives concatenated, partial returned on error')

if __name__ == '__main__':
    main()
