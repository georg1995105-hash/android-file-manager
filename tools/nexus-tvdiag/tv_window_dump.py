#!/usr/bin/env python3
"""Fresh Android 9 emulator accessibility capture using public UiAutomation.

Only the disposable API28 emulator may install this tiny QA-only probe. The
probe has its own process/package, no Activity, no permissions, and no UI
actions. It cannot change the app under test. Every observation reads a current
interactive window, and is verified against a unique file written on-device.
This is never part of the production APK.
"""
import atexit
import hashlib
import os
import re
import subprocess as sp
import tempfile
import time
import uuid
import zipfile
import xml.etree.ElementTree as ET
from pathlib import Path

PACKAGE = "io.nexusqa.windowprobe"
JAVA = r'''package io.nexusqa.windowprobe;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.os.Bundle;
import android.os.SystemClock;
import android.graphics.Rect;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.util.Xml;
import org.xmlpull.v1.XmlSerializer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

public final class Probe extends Instrumentation {
    private String nonce;
    private int nodes;
    private static String text(CharSequence source) {
        if (source == null) return "";
        String value = source.toString();
        StringBuilder safe = new StringBuilder(value.length());
        for (int i=0; i<value.length();) {
            int cp=value.codePointAt(i); i+=Character.charCount(cp);
            if (cp==9 || cp==10 || cp==13 || (cp>=32 && cp<=0xd7ff) ||
                (cp>=0xe000 && cp<=0xfffd) || (cp>=0x10000 && cp<=0x10ffff))
                safe.appendCodePoint(cp);
        }
        return safe.toString();
    }
    private static void at(XmlSerializer s, String k, Object v) throws Exception {
        s.attribute(null,k,String.valueOf(v));
    }
    private void dump(XmlSerializer s, AccessibilityNodeInfo n, int index, int depth) throws Exception {
        if (depth>100 || ++nodes>20000) throw new Exception("Abnormal hierarchy size");
        s.startTag(null,"node");
        at(s,"index",index); at(s,"class",text(n.getClassName()));
        at(s,"package",text(n.getPackageName())); at(s,"text",text(n.getText()));
        at(s,"content-desc",text(n.getContentDescription()));
        at(s,"resource-id",text(n.getViewIdResourceName()));
        at(s,"checkable",n.isCheckable()); at(s,"checked",n.isChecked());
        at(s,"clickable",n.isClickable()); at(s,"enabled",n.isEnabled());
        at(s,"focusable",n.isFocusable()); at(s,"focused",n.isFocused());
        at(s,"scrollable",n.isScrollable()); at(s,"long-clickable",n.isLongClickable());
        at(s,"selected",n.isSelected()); at(s,"password",n.isPassword());
        at(s,"editable",n.isEditable());
        Rect r=new Rect(); n.getBoundsInScreen(r); at(s,"bounds",r.toShortString());
        for(int i=0;i<n.getChildCount();i++){
            AccessibilityNodeInfo c=n.getChild(i);
            if(c==null) continue;
            try{if(c.isVisibleToUser()) dump(s,c,i,depth+1);}finally{c.recycle();}
        }
        s.endTag(null,"node");
    }
    @Override public void onCreate(Bundle b) {
        super.onCreate(b); nonce=b.getString("nonce",""); start();
    }
    @Override public void onStart(){
        Bundle result=new Bundle();
        try {
            if(!nonce.matches("[0-9a-f]{32}")) throw new Exception("Invalid capture id");
            UiAutomation ua=getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
            AccessibilityServiceInfo info=ua.getServiceInfo();
            info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS | AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
            ua.setServiceInfo(info);
            // Do not wait for global idle: IME/cursor events may prevent idle.
            SystemClock.sleep(120);
            List<AccessibilityWindowInfo> windows=new ArrayList<>(ua.getWindows());
            Collections.sort(windows, new Comparator<AccessibilityWindowInfo>() {
                @Override public int compare(AccessibilityWindowInfo a, AccessibilityWindowInfo b) {
                    return Integer.compare(b.getLayer(),a.getLayer());
                }
            });
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            XmlSerializer s=Xml.newSerializer();
            s.setOutput(bytes,"UTF-8"); s.startDocument("UTF-8",true); s.startTag(null,"hierarchy");
            at(s,"nexus-capture",nonce); at(s,"nexus-source","UiAutomation.getWindows");
            boolean found=false;
            try{
                for(AccessibilityWindowInfo w:windows){
                    // Ignore the keyboard itself, not the live application window it covers.
                    // A current focused system dialog is retained rather than falsely
                    // selecting the underlying application. Prefer a higher visible
                    // application dialog/popup to its Activity underneath.
                    int type=w.getType();
                    if(type!=AccessibilityWindowInfo.TYPE_APPLICATION &&
                       !(type==AccessibilityWindowInfo.TYPE_SYSTEM && (w.isFocused() || w.isActive()))) continue;
                    AccessibilityNodeInfo root=w.getRoot();
                    if(root==null) continue;
                    try{
                        String owner=text(root.getPackageName());
                        if(owner.isEmpty() || owner.equals("io.nexusqa.windowprobe")) continue;
                        at(s,"nexus-window-id",w.getId()); at(s,"nexus-window-layer",w.getLayer());
                        at(s,"nexus-window-type",type); at(s,"nexus-window-active",w.isActive());
                        at(s,"nexus-window-focused",w.isFocused()); at(s,"nexus-window-owner",owner);
                        dump(s,root,0,0); found=true; break;
                    }finally{root.recycle();}
                }
            }finally{for(AccessibilityWindowInfo w:windows)w.recycle();}
            if(!found || nodes==0) throw new Exception("No live interactive application window");
            s.endTag(null,"hierarchy");s.endDocument();s.flush();
            byte[] data=bytes.toByteArray();
            if(data.length>4*1024*1024) throw new Exception("Hierarchy size exceeded");
            File dir=getTargetContext().getExternalCacheDir();
            if(dir==null) throw new Exception("QA-only cache unavailable");
            File f=new File(dir,nonce+".xml");
            if(f.exists()) throw new Exception("Capture must be unique");
            try(FileOutputStream file=new FileOutputStream(f)){file.write(data);}
            StringBuilder sha=new StringBuilder();
            for(byte b:MessageDigest.getInstance("SHA-256").digest(data)) sha.append(String.format(java.util.Locale.US,"%02x",b&255));
            result.putString("capture",nonce);
            result.putString("path",f.getAbsolutePath());
            result.putString("sha256",sha.toString());
            finish(-1,result);
        }catch(Exception e){
            result.putString("error",e.getClass().getName()+": "+e.getMessage());
            finish(0,result);
        }
    }
}
'''

def _run(*argv, timeout=30):
    return sp.check_output([str(x) for x in argv], stderr=sp.STDOUT, timeout=timeout)

_installed=False

def _cleanup():
    try: _run("adb","uninstall",PACKAGE,timeout=10)
    except (OSError,sp.SubprocessError): pass

def _precondition():
    if _run("adb","shell","getprop","ro.build.version.sdk").strip()!=b"28":
        raise AssertionError("QA window probe requires exact API28")
    if not any(_run("adb","shell","getprop",p).strip()==b"1" for p in ("ro.kernel.qemu","ro.boot.qemu")):
        raise AssertionError("QA window probe is restricted to the disposable emulator")
    if b"package:"+PACKAGE.encode() in _run("adb","shell","pm","list","packages",PACKAGE).splitlines():
        raise AssertionError("Refusing to overwrite an existing QA probe")

def _build_install():
    global _installed
    if _installed: return
    _precondition()
    sdk=Path(os.environ.get("ANDROID_HOME") or os.environ["ANDROID_SDK_ROOT"])
    version=lambda p:tuple(int(x) for x in re.findall(r"\d+",p.name)) or (0,)
    platforms=sorted((p for p in (sdk/"platforms").glob("android-*") if (p/"android.jar").is_file()),key=version)
    builds=sorted((p for p in (sdk/"build-tools").glob("*") if all((p/x).is_file() for x in ("aapt","d8","apksigner"))),key=version)
    if not platforms or not builds:
        raise AssertionError("Existing Android SDK platform/build-tools required; no downloads")
    jar=platforms[-1]/"android.jar";bt=builds[-1]
    with tempfile.TemporaryDirectory(prefix="nexus-qa-tv-window-") as tmp:
        tmp=Path(tmp);src=tmp/"Probe.java";src.write_text(JAVA,encoding="utf-8")
        manifest=tmp/"AndroidManifest.xml"
        manifest.write_text('<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="'+PACKAGE+'"><uses-sdk android:minSdkVersion="28" android:targetSdkVersion="28"/><application android:hasCode="true" android:testOnly="true"/><instrumentation android:name=".Probe" android:targetPackage="'+PACKAGE+'"/></manifest>',encoding="utf-8")
        classes=tmp/"classes";classes.mkdir();dex=tmp/"dex";dex.mkdir()
        _run("javac","-source","8","-target","8","-classpath",jar,"-d",classes,src)
        _run("jar","cf",tmp/"probe.jar","-C",classes,".")
        _run(bt/"d8","--min-api","28","--lib",jar,"--output",dex,tmp/"probe.jar",timeout=60)
        apk=tmp/"probe.apk";_run(bt/"aapt","package","-f","-M",manifest,"-I",jar,"-F",apk)
        with zipfile.ZipFile(apk,"a",compression=zipfile.ZIP_DEFLATED) as z:
            z.write(dex/"classes.dex","classes.dex")
        # A local disposable key, never the application's signing key.
        key=tmp/"qa.jks"
        _run("keytool","-genkeypair","-noprompt","-keystore",key,"-storepass","android","-keypass","android","-alias","qa","-keyalg","RSA","-keysize","2048","-validity","1","-dname","CN=Disposable emulator QA")
        signed=tmp/"probe-signed.apk"
        _run(bt/"apksigner","sign","--ks",key,"--ks-pass","pass:android","--out",signed,apk)
        _run(bt/"apksigner","verify","--min-sdk-version","28",signed)
        receipt=_run("adb","install","-t",signed,timeout=60)
        if b"Success" not in receipt: raise AssertionError("QA probe install failed")
        _installed=True
        atexit.register(_cleanup)

def _receipt(raw,nonce):
    """No stale/preexisting filename, no raw XML through ambiguous shell output."""
    def value(key):
        m=re.search(r"(?m)^INSTRUMENTATION_RESULT: "+key+r"=(.*?)\s*$",raw)
        return m[1] if m else ""
    if "INSTRUMENTATION_CODE: -1" not in raw or value("capture")!=nonce:
        raise AssertionError("Fresh interactive window query failed: "+raw[-250:])
    path=value("path");sha=value("sha256")
    if not re.fullmatch(r"(?:/storage/emulated/0|/sdcard)/Android/data/io\.nexusqa\.windowprobe/cache/"+nonce+r"\.xml",path):
        raise AssertionError("Unexpected QA probe path")
    if not re.fullmatch(r"[0-9a-f]{64}",sha):
        raise AssertionError("Missing on-device XML checksum")
    return path,sha

def read_windows():
    _build_install()
    last=None
    for _ in range(3):
        nonce=uuid.uuid4().hex;path=None
        try:
            raw=_run("adb","shell","am","instrument","-w","-r","-e","nonce",nonce,PACKAGE+"/.Probe",timeout=25).decode(errors="replace")
            path,sha=_receipt(raw,nonce)
            with tempfile.TemporaryDirectory(prefix="nexus-tv-window-xml-") as tmp:
                local=Path(tmp)/"window.xml"
                _run("adb","pull",path,local,timeout=15)
                data=local.read_bytes()
            if hashlib.sha256(data).hexdigest()!=sha:
                raise AssertionError("Fresh XML checksum mismatch")
            root=ET.fromstring(data)
            if (root.tag!="hierarchy" or root.get("nexus-capture")!=nonce or
                root.get("nexus-source")!="UiAutomation.getWindows" or
                not root.get("nexus-window-owner") or len(root.findall("node"))!=1):
                raise AssertionError("Fresh XML window identity unavailable")
            return root
        except (OSError,sp.SubprocessError,ET.ParseError,AssertionError) as err:
            last=err
        finally:
            if path is not None:
                try: _run("adb","shell","rm","-f",path,timeout=10)
                except (OSError,sp.SubprocessError): pass
        time.sleep(.25)
    raise AssertionError("Unable to capture an actual fresh interactive API28 window: "+str(last))
