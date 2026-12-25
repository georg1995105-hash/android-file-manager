#!/usr/bin/env python3
"""Diagnostic-only real native IME/D-pad saved-link path on disposable API28 TV.
This deliberately does not pretend a stale UIAutomator root is the focused dialog.
"""
import json,os,re,runpy,sys,time,uuid,hashlib,xml.etree.ElementTree as ET
from pathlib import Path
lib=None
out=None
pkg=None
counter=0
event_log=[]
root_window=None

def configure(ctx):
    global lib,out,pkg,shell,cmd,key,ui,matches,focus,target_for,bounds,words,activate,remote,wait,nav,launch,counter,event_log,root_window
    lib=ctx
    out=Path(ctx["out"]);out.mkdir(parents=True,exist_ok=True)
    shell,cmd,key,ui=map(ctx.get,("shell","cmd","key","ui"))
    matches,focus,target_for,bounds,words=map(ctx.get,("matches","focus","target_for","bounds","words"))
    activate,remote,wait,nav,launch=map(ctx.get,("activate","remote","wait","nav","launch"))
    pkg=ctx["pkg"]
    assert ctx["tv"],"Real TV link path is not a touch replacement"
    assert shell("getprop","ro.kernel.qemu")=="1" or shell("getprop","ro.boot.qemu")=="1","Disposable emulator only"
    assert shell("getprop","ro.build.version.sdk")=="28","Expected exact TV9 acceptance"
    counter=0;event_log=[];root_window=None

def strict_current_editor(raw):
    """Known Android 9 CURRENT client attributes only, never StartInputHistory."""
    lines=raw.splitlines();editors=[]
    for i,line in enumerate(lines):
        anchor=re.search(r"\b(mCurrentTextBoxAttribute|mCurrentEditorInfo|mInputEditorInfo|mCurAttribute)\s*[:=]",line)
        if not anchor:continue
        if re.search(r"(?:=|:)\s*null\b",line):continue
        # AOSP EditorInfo.dump indents current attributes beneath this header.
        base=len(line)-len(line.lstrip());part=[line]
        for other in lines[i+1:i+16]:
            if other.strip() and len(other)-len(other.lstrip())<=base:break
            part.append(other)
        block="\n".join(part)
        pk=re.search(r"\bpackageName=([a-zA-Z0-9._]+)\b",block)
        tp=re.search(r"\binputType=(0x[0-9a-fA-F]+|\d+)\b",block)
        act=re.search(r"\bimeOptions=(0x[0-9a-fA-F]+|\d+)\b",block)
        if pk and tp:
            t=int(tp[1],0)
            role=("address" if t&0xfff==0x11 else "note" if (t&0xf)==1 and t&0x20000 else "title" if t&0xfff==1 else "other")
            editors.append({"source":anchor[1],"owner":pk[1],"inputType":hex(t),"role":role,"imeOptions":act[1] if act else None})
    def unique(rows):
        owned=[x for x in rows if x["owner"]==pkg]
        return owned[0] if owned and len({x["role"] for x in owned})==1 else None
    # App InputMethodManager current attribute is authoritative even when a
    # hidden native IME still retains its prior editor. Service fallback is
    # usable only when that native keyboard is actually visible.
    client=unique([x for x in editors if x["source"] in ("mCurrentTextBoxAttribute","mCurrentEditorInfo","mCurAttribute")])
    service=unique([x for x in editors if x["source"]=="mInputEditorInfo"])
    return client,service,editors

def native_state():
    raw=shell("dumpsys","input_method")
    win=shell("dumpsys","window","windows")
    activity=shell("dumpsys","activity","activities")
    focus_lines=[l.strip() for l in (win+"\n"+activity).splitlines() if re.search(r"\bmCurrentFocus=",l)]
    prefer=next((x for x in focus_lines if "Window{" in x), "")
    token=re.search(r"Window\{([a-zA-Z0-9]+)\s",prefer)
    current_window=token[1] if token else ""
    client,service,editors=strict_current_editor(raw)
    bit=re.findall(r"\bmImeWindowVis=([^\r\n]*)",raw)
    # AOSP Android 9 imeWindowStatusToString() emits exactly Active|Visible.
    visible_bit=any((bool(int(v.strip(),0)&2) if re.fullmatch(r"0x[0-9a-fA-F]+|\d+",v.strip()) else "Visible" in v.strip().split("|")) for v in bit)
    shown=bool(re.search(r"\b(?:mInputShown|mIsInputViewShown|mInputViewShown|mWindowVisible)\s*=\s*true\b",raw))
    ime_focus=bool(re.search(r"(?:InputMethod|inputmethod\.(?:tv|latin)|com\.google\.android\.inputmethod\.tv)",prefer,re.I))
    current_app=pkg in prefer
    visible_window=False
    for block in re.split(r"(?m)^\s*Window #\d+",win):
        if not re.search(r"(?:\bty=INPUT_METHOD\b|\btype=2011\b|Window\{[^\n]* InputMethod\})",block):continue
        if re.search(r"\bmHasSurface=true\b",block) and re.search(r"\bmViewVisibility=0x0\b",block) and not re.search(r"\bmDestroying=true\b|\bmPolicyVisibility=false\b",block):
            if re.search(r"\b(?:isOnScreen|isVisible|isReadyForDisplay)(?:\(\))?=true\b",block):visible_window=True
    # Active native keyboard must be shown by system and associated with this editor.
    keyboard_surface=visible_bit or (shown and (ime_focus or visible_window))
    editor=client or (service if keyboard_surface else None)
    if keyboard_surface and client and service and client["role"]!=service["role"]:
        editor=None  # wait for the real current connection to converge
    native_visible=bool(editor and keyboard_surface)
    state={"windowToken":current_window,"focusLine":prefer,"currentAppWindow":current_app,"imeFocusedWindow":ime_focus,
           "imeVisible":native_visible,"imeVisibleBit":visible_bit,"imeVisibleWindow":visible_window,"imeShownField":shown,
           "editor":editor,"currentEditorBlocks":editors}
    # The disposable AVD contains only a controlled synthetic link; omit other
    # full system dump contents, but retain current fields/window proof.
    lines=raw.splitlines()
    keep=set()
    for i,line in enumerate(lines):
        if re.search(r"mCurrentTextBoxAttribute|mCurAttribute|mInputEditorInfo|mCurrentEditorInfo",line):
            keep.add(i)
            for k in range(i+1,min(i+12,len(lines))):
                if re.search(r"inputType=|imeOptions=|packageName=|fieldId=|initialSelStart=|initialSelEnd=",lines[k]):keep.add(k)
        if re.search(r"mImeWindowVis=|mInputShown=|mInputViewShown=|mWindowVisible=|mShowRequested=|mCurFocusedWindow=|mServedView=",line):keep.add(i)
    state["imeEvidence"]=[lines[i].strip()[:400] for i in sorted(keep)][:70]
    state["windowEvidence"]=[l.strip()[:300] for l in win.splitlines() if re.search(r"mCurrentFocus|mFocusedApp|Window\{.*(?:InputMethod|io\.personal\.filemanager)|mHasSurface=|mViewVisibility=|ty=INPUT_METHOD",l,re.I)][:70]
    return state

def capture(label):
    global counter
    counter+=1;stem=f"{counter:02d}-{label}"
    st=native_state()
    try:
        v=ui();ET.ElementTree(v).write(out/(stem+".xml"),encoding="utf-8",xml_declaration=True)
        st["accessibleLabels"]=[{"text":n.get("text",""),"desc":n.get("content-desc",""),"pkg":n.get("package",""),"focused":n.get("focused"),"id":n.get("resource-id","")} for n in v.iter("node") if n.get("text") or n.get("content-desc") or n.get("focused")=="true"][:70]
    except Exception as e:st["hierarchyError"]=str(e)[:180]
    try:
        png=lib["capture_png"]();path=out/(stem+".png");path.write_bytes(png)
        lib["images"].append({"name":stem,"file":path.name,"sha256":hashlib.sha256(png).hexdigest(),
            "width":int.from_bytes(png[16:20],"big"),"height":int.from_bytes(png[20:24],"big")})
    except Exception as e:st["pngError"]=str(e)[:180]
    (out/(stem+"-editor-state.json")).write_text(json.dumps(st,ensure_ascii=False,indent=2))
    event_log.append({"label":label,"state":st})
    print(label, json.dumps({k:st[k] for k in ("windowToken","focusLine","imeVisible","editor")},ensure_ascii=False))
    return st

def current_a11y(role):
    try:v=ui()
    except Exception:return False
    if not matches(v,("Новая ссылка","Изменить ссылку")):return False
    f=focus(v)
    label={"address":"Адрес (URL)","title":"Название","note":"Заметка (необязательно)"}[role]
    tag="@nexus_link_"+role
    nodes=matches(v,tag) or matches(v,label)
    return bool(f is not None and any(lib["hit"](f,target_for(v,n)) for n in nodes))
def dialog_owned(st):
    # Separate actual focused app window, native keyboard for the active app
    # editor, or an exposed actual editor hierarchy. Never rely on stale root text.
    return (st["currentAppWindow"] and st["windowToken"] and st["windowToken"]!=root_window) or bool(st["editor"] and (st["currentAppWindow"] or st["imeVisible"]))
def await_field(role,keyboard=False,attempts=8):
    for _ in range(attempts):
        st=native_state()
        # A current EditorInfo of the precise role is required for hardware text.
        if st["editor"] and st["editor"]["role"]==role and (dialog_owned(st) or current_a11y(role)):
            if not keyboard or st["imeVisible"]:return st
        time.sleep(.4)
    raise AssertionError(f"Native current EditorInfo did not prove {role} editor (keyboard={keyboard})")
def close_keyboard(role):
    st=await_field(role)
    if not st["imeVisible"]:return
    capture("confirmed-native-keyboard-before-back")
    key(4)
    for _ in range(8):
        s=native_state()
        if (not s["imeVisible"] and s["currentAppWindow"] and s["editor"] and s["editor"]["role"]==role):
            capture("editor-after-native-back");return
        time.sleep(.4)
    raise AssertionError("Native keyboard Back did not restore actual "+role+" editor")
def form_tree(title,attempts=8):
    for _ in range(attempts):
        v=ui()
        st=native_state()
        if st["currentAppWindow"] and not st["imeVisible"] and matches(v,title) and matches(v,"@nexus_tv_link_editor") and matches(v,"@nexus_link_field_address") and matches(v,"@nexus_link_field_title") and matches(v,"@nexus_link_field_note"):
            return v
        time.sleep(.4)
    raise AssertionError("Actual TV link field form not visible: "+title)
def assert_field_row(v,role,expected):
    nodes=matches(v,"@nexus_link_field_"+role)
    assert len(nodes)==1,"Exact TV field row required: "+role
    node=nodes[0]
    value=[t for child in node.iter("node") for t in words(child)]
    assert any(expected==t or expected in t for t in value),f"Actual {role} row does not display entered value"
def open_field(role,title):
    form_tree(title)
    activate("@nexus_link_field_"+role)
    capture("real-field-"+role+"-activated")
    try:
        st=await_field(role,keyboard=True,attempts=6)
    except AssertionError:
        # A regular OK on the only actual current app editor is supported,
        # without sending text to an unknown/previous field.
        st=await_field(role,attempts=4)
        assert current_a11y(role),"Only actual active form field can request the keyboard"
        key(23);st=await_field(role,keyboard=True)
    capture("native-keyboard-"+role+"-opened")
    return st
def finish_field(role,title,expected):
    close_keyboard(role)
    activate("@nexus_link_field_done")
    v=form_tree(title)
    if expected is not None:assert_field_row(v,role,expected)
    capture("real-field-"+role+"-confirmed")
    return v
def fill_field(role,title,value,append=False):
    open_field(role,title)
    if append:shell("input","keyevent","KEYCODE_MOVE_END")
    shell("input","text",value);await_field(role,keyboard=True)
    capture("hardware-"+role+"-entered")
    return finish_field(role,title,None if append else value)
def native_title_symbol():
    tree=ui()
    letters=[(n,t) for n in tree.iter("node") for t in words(n) if re.search(r"(?:inputmethod|keyboard)",n.get("package",""),re.I) and len(t)==1 and t.isalnum() and lib["visible"](n)]
    expected_native=None
    if letters:
        current=focus(tree)
        choice=next(((n,t) for n,t in letters if current is None or not lib["hit"](current,target_for(tree,n))),None)
        if choice:
            n,expected_native=choice
            remote(expected_native,target_box=bounds(target_for(tree,n)))
            capture("native-visible-key-focused")
        else:key(22);capture("native-key-right")
    else:
        key(22);capture("native-key-right")
    await_field("title",keyboard=True)
    key(23);await_field("title",keyboard=True);capture("native-center-symbol")
    return expected_native
def saved_record(suffix,url):
    for _ in range(8):
        v=ui()
        titles=[(n,t) for n in v.iter("node") for t in words(n) if t.endswith(suffix) and len(t)==len(suffix)+1 and not t[0].isspace()]
        if titles:
            assert len({t for n,t in titles})==1,"Unexpected duplicate saved fixture"
            n,title=titles[0];card=target_for(v,n)
            assert any(t==url for child in card.iter() for t in words(child)),"Saved title not associated with exact entered URL on the real row"
            return v,n,title
        time.sleep(.4)
    raise AssertionError("Saved title lacks exactly one real native-keyboard symbol + expected suffix, or record not visible")
def proof_same_card(v,n):
    f=focus(v);return f is not None and lib["within_card"](f,target_for(v,n))

def dismiss_saved_search_keyboard(v,title):
    # In r2 API28 focus on the saved-list search was real, but the
    # native TV keyboard remained visibly open and consumed the D-pad.
    # Treat Back only as a proven keyboard dismissal, not a way to jump
    # arbitrarily around screens. The saved card must remain on this screen.
    state=native_state()
    if not state["imeVisible"]:
        return v,False
    def owned_search(st,tree):
        f=focus(tree)
        editor=st["editor"] or {}
        return (st["imeVisible"] and (st["currentAppWindow"] or st["imeFocusedWindow"])
                and editor.get("owner")==pkg and f is not None
                and f.get("package")==pkg and f.get("class")=="android.widget.EditText"
                and bool(matches(tree,"Поиск ссылок")) and bool(matches(tree,title)))
    assert owned_search(state,v), "Refuse Back outside the actual saved-list native search keyboard"
    capture("saved-list-search-native-keyboard-before-back")
    state=native_state()
    if not state["imeVisible"]:
        current=ui()
        assert matches(current,title),"Saved card lost while native keyboard closed"
        return current,False
    assert owned_search(state,ui()),"Saved-list native search focus changed before Back"
    key(4)
    for _ in range(10):
        current=ui()
        after=native_state()
        assert matches(current,title) and matches(current,"Поиск ссылок"),"Native keyboard Back left the saved links screen"
        if after["currentAppWindow"] and not after["imeVisible"]:
            capture("saved-list-search-native-keyboard-closed")
            return current,True
        time.sleep(.25)
    raise AssertionError("Native saved-list keyboard did not close after one confirmed Back")

def prove_saved_search_remote(title,query):
    # Direct r2 video/XML proved the native IME opened from arrows alone.
    # The new UI must not mask that regression with our general Back recovery.
    v=ui()
    tag="@nexus_links_search"
    tagged=matches(v,tag)
    assert len(tagged)==1,"Actual TV saved-link search tag missing"
    dest=bounds(target_for(v,tagged[0]))
    remote(tag,target_box=dest)

    def field(tree):
        f=focus(tree)
        exact=matches(tree,tag)
        assert len(exact)==1 and f is not None and f.get("package")==pkg and f.get("class")=="android.widget.EditText", "Physical D-pad did not focus the actual saved-link editor"
        assert bounds(f)==bounds(target_for(tree,exact[0])), "Saved-link search focus geometry differs"
        return f

    def hidden(st):
        return st["currentAppWindow"] and not st["imeVisible"] and not st["imeVisibleBit"] and not st["imeVisibleWindow"]

    v=ui();field(v)
    time.sleep(.35)
    assert hidden(native_state()),"Unsolicited native IME after D-pad-only search focus"
    capture("saved-search-directed-focus-no-native-ime")
    assert hidden(native_state()),"Native IME appeared without explicit Center"

    def await_keyboard():
        for _ in range(12):
            current=ui()
            state=native_state()
            editor=state["editor"] or {}
            if state["imeVisible"] and editor.get("owner")==pkg:
                field(current)
                assert int(editor.get("inputType","0"),0)&15==1,"Actual saved-link input is not a text editor"
                assert int(editor.get("imeOptions","0"),0)&255==3,"Actual saved-link IME Search action missing"
                return current
            time.sleep(.25)
        raise AssertionError("Explicit physical OK/Enter did not open the saved-link native IME")

    def await_back(expected_query):
        for _ in range(12):
            current=ui()
            if hidden(native_state()):
                assert field(current).get("text") == expected_query,"Native Back lost actual typed query"
                assert matches(current,title),"Native Back left the saved links screen"
                return current
            time.sleep(.25)
        raise AssertionError("Native keyboard did not close on one real Back")

    key(23)  # real TV remote Center on the exact search EditText
    await_keyboard();capture("saved-search-center-opens-ime")
    shell("input","text",query)
    for _ in range(12):
        current=ui()
        if field(current).get("text")==query and matches(current,title):
            break
        time.sleep(.25)
    else:
        raise AssertionError("Typed search text did not produce the actual saved link")
    capture("saved-search-typed-real-matching-link")
    key(4);await_back(query);capture("saved-search-back-keeps-query")
    # Verify the alternate explicit Enter gesture without focus/touch shortcuts.
    key(66);await_keyboard();capture("saved-search-enter-reopens-ime")
    key(4);await_back(query)
    # Clear remains a real separately reachable action, not an injected state.
    activate("Очистить")
    v=ui()
    assert matches(v,"Поиск ссылок") and matches(v,title),"Search Clear did not retain the real saved link"
    assert hidden(native_state()),"Clear unexpectedly summoned native IME"
    capture("saved-search-clear-real-action")
    # This first post-search card navigation must succeed directly: no Back
    # fallback here can conceal the unsolicited-IME focus regression.
    card=target_for(v,matches(v,title)[0])
    remote(title,target_box=bounds(card))
    v=ui();card=target_for(v,matches(v,title)[0])
    assert focus(v) is not None and bounds(focus(v))==bounds(card),"D-pad after Back did not focus the real saved link"
    assert hidden(native_state()),"Native keyboard reappeared during normal card navigation"
    capture("saved-card-directed-focus-after-search-back")

def open_existing(v,n):
    # The natural TV path focuses the saved card first, then its distinct
    # overflow. Do not equate the card's focus with the nested action.
    title=next((t for t in words(n) if t),None)
    assert title
    def card_for(tree):
        nodes=matches(tree,title)
        assert len(nodes)==1,"Exact saved-card title required"
        card=target_for(tree,nodes[0])
        assert bounds(card)!=bounds(nodes[0]) and card.get("focusable")=="true" and card.get("clickable")=="true", "Actual saved link title must belong to its own focusable card"
        return card
    v,back_sent=dismiss_saved_search_keyboard(v,title)
    card_box=bounds(card_for(v))
    try:
        remote(title,target_box=card_box)
    except AssertionError:
        # A directional traversal can itself enter the text field on API28.
        # Retry exactly once, only if a real native keyboard is now proved,
        # and this invocation has not already dismissed one.
        if back_sent:
            raise
        current=ui()
        current,dismissed=dismiss_saved_search_keyboard(current,title)
        if not dismissed:
            raise
        card_box=bounds(card_for(current))
        remote(title,target_box=card_box)
    v=ui()
    matches_title=matches(v,title)
    assert matches_title,"Saved card disappeared during navigation"
    card=next((target_for(v,t) for t in matches_title if bounds(target_for(v,t))==card_box),None)
    assert card is not None and focus(v) is not None and bounds(focus(v))==card_box,"D-pad did not focus the actual saved card"
    capture("saved-card-focused-before-actions")
    nested=[target_for(v,t) for t in card.iter("node") if "Действия" in t.get("content-desc","")]
    assert len(nested)==1 and nested[0].get("focusable")=="true" and nested[0].get("clickable")=="true" and bounds(nested[0])!=card_box,"Saved card must retain separately focusable overflow"
    action_box=bounds(nested[0])
    try:
        # Directional focus can be reached from inside the card without
        # starting the global traversal on the distant top navigation bar.
        remote("Действия",target_box=action_box)
    except AssertionError:
        capture("saved-card-actions-focus-unreachable")
        raise
    current=ui()
    f=focus(current)
    assert f is not None and bounds(f)==action_box and lib["independent"](f),"D-pad did not focus separate overflow action"
    capture("saved-card-actions-actually-focused")
    key(23)
    capture("link-menu-open")
    activate("Изменить")
    return form_tree("Изменить ссылку")
def save_form(title):
    form_tree(title);activate("@nexus_link_save")
def probe():
    global root_window
    suffix="NexusProbeTV"+uuid.uuid4().hex[:8]
    url="https://example.invalid/nexus-tv-"+suffix.lower()
    note="NexusNote"+uuid.uuid4().hex[:8]
    edit_suffix="Updated"+uuid.uuid4().hex[:4]
    lib["tv_set_links_visibility"](True, "tv-links-enable")
    lib["tv_verify_links_visibility_restart"](True, "tv-links-enabled-restart")
    nav("Ссылки")
    capture("links-before-add")
    root_window=native_state()["windowToken"]
    v=ui();activate("@nexus_links_add" if matches(v,"@nexus_links_add") else "Добавить ссылку")
    form_tree("Новая ссылка");capture("real-add-open")
    fill_field("address","Новая ссылка",url)
    open_field("title","Новая ссылка")
    expected_native=native_title_symbol()
    shell("input","text",suffix);await_field("title",keyboard=True);capture("hardware-title-suffix-entered")
    finish_field("title","Новая ссылка",suffix)
    fill_field("note","Новая ссылка",note)
    save_form("Новая ссылка")
    v,n,title=saved_record(suffix,url)
    if expected_native is not None:assert title[0]==expected_native,"Saved native symbol differs from the focused visible keyboard key"
    event_log.append({"label":"native-symbol-proven-by-saved-record","symbol":title[0],"expectedVisibleNativeKey":expected_native,"title":title,"url":url})
    lib["snap"]("tv-link-saved-native-prefix")
    launch();nav("Ссылки")
    v,n,restarted=saved_record(suffix,url)
    assert restarted==title,"Saved actual link title changed after restart"
    lib["snap"]("tv-link-after-restart")
    prove_saved_search_remote(title,suffix)
    v,n,restarted=saved_record(suffix,url)
    assert restarted==title,"Saved actual link title changed during search"
    v=open_existing(v,n)
    for role,expected in (("address",url),("title",title),("note",note)):assert_field_row(v,role,expected)
    capture("edit-existing-persisted-fields")
    v=fill_field("title","Изменить ссылку",edit_suffix,append=True)
    assert_field_row(v,"title",title+edit_suffix)
    save_form("Изменить ссылку")
    wanted_title=title+edit_suffix
    v,n,updated=saved_record(suffix+edit_suffix,url)
    assert updated==wanted_title,"Actual edit did not save updated title"
    lib["snap"]("tv-link-edited-saved")
    launch();nav("Ссылки")
    v,n,restarted=saved_record(suffix+edit_suffix,url)
    assert restarted==wanted_title,"Edited record missing after restart"
    v=open_existing(v,n)
    for role,expected in (("address",url),("title",wanted_title),("note",note)):assert_field_row(v,role,expected)
    capture("edited-persisted-fields-after-restart")
    key(4)
    v,n,after_back=saved_record(suffix+edit_suffix,url)
    assert after_back==wanted_title and proof_same_card(v,n),"Ordinary Back did not retain the saved link and focus of its row"
    lib["snap"]("tv-link-edit-back")
    remote(wanted_title);key(23);time.sleep(.7)
    activity=shell("dumpsys","activity","activities")
    resumed=next((l for l in activity.splitlines() if re.search(r"(?:mResumedActivity|topResumedActivity|ResumedActivity)\s*[:=]",l)),"")
    if resumed and pkg not in resumed and not re.search(r"ResolverActivity|ChooserActivity",resumed):
        key(4);v,n,again=saved_record(suffix+edit_suffix,url)
        assert again==wanted_title and proof_same_card(v,n),"External browser Back lost actual link focus"
        lib["snap"]("tv-link-browser-back")
    else:
        if re.search(r"ResolverActivity|ChooserActivity",resumed):key(4);saved_record(suffix+edit_suffix,url)
        lib["issues"].append("External browser round-trip unverified on this TV image; no replacement handler installed")
    # The optional nav preference must never delete or reset a saved record.
    # Prove both persisted visibility states and re-open the exact edited record
    # (generated title/URL/note, not data inferred from the last screenshot).
    lib["tv_set_links_visibility"](False, "tv-links-disable")
    lib["tv_verify_links_visibility_restart"](False, "tv-links-disabled-restart")
    lib["tv_set_links_visibility"](True, "tv-links-reenable")
    lib["tv_verify_links_visibility_restart"](True, "tv-links-reenabled-restart")
    nav("Ссылки")
    root_window=native_state()["windowToken"]
    v,n,again=saved_record(suffix+edit_suffix,url)
    assert again==wanted_title, "Edited link changed or disappeared while its TV tab was hidden"
    v=open_existing(v,n)
    for role,expected in (("address",url),("title",wanted_title),("note",note)):assert_field_row(v,role,expected)
    capture("edited-persisted-fields-after-tab-hide")
    key(4)
    v,n,again=saved_record(suffix+edit_suffix,url)
    assert again==wanted_title and proof_same_card(v,n),"Back after visibility round-trip lost exact saved link/focus"
    lib["snap"]("tv-link-retained-after-visibility-roundtrip")
    lib["tv_set_links_visibility"](False, "tv-links-final-hide")
    lib["tv_verify_links_visibility_restart"](False, "tv-links-final-hidden-restart")

def run_tv_links(ctx):
    """Common full-gate and standalone diagnostic path; raises on real failure."""
    configure(ctx)
    try:probe()
    except Exception:
        try:capture("failure-real-tv-links")
        except Exception:pass
        raise
    finally:
        (out/"native-editor-evidence.json").write_text(json.dumps(event_log,ensure_ascii=False,indent=2))

def main():
    assert len(sys.argv)==2,"usage: tv_links_probe.py OUTPUT_DIRECTORY"
    output=Path(sys.argv[1]);output.mkdir(parents=True,exist_ok=True)
    sys.argv=[str(Path(__file__).with_name("visual.py")),"tv",str(output)]
    ctx=runpy.run_path(sys.argv[0],run_name="nexus_tv_probe_library")
    def one_links_view():run_tv_links(ctx)
    one_links_view.__name__="links_view"
    ctx["check"](one_links_view)
    return ctx["finish_manifest"](diagnostic_only=True)

if __name__=="__main__":raise SystemExit(main())
