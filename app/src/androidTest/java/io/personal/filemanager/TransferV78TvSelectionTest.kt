package io.personal.filemanager

import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The real hold/short key, adjacency and destructive confirmation scenario.
 * Existing signed .30 was observed to require scrolling through ten list rows.
 * Same installation and disposable documents only; no focus or click semantics action. */
@RunWith(AndroidJUnit4::class)
class TransferV78TvSelectionTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    val inst get() = InstrumentationRegistry.getInstrumentation()
    private val proof by lazy { File(inst.targetContext.getExternalFilesDir(null), "v78-selection-proof").apply { mkdirs() } }
    private fun report(s: String) {
        android.util.Log.i("TransferV78Selection", s)
        File(proof, "results.txt").appendText(s + "\n")
    }
    private fun shot(name: String) {
        val b = inst.uiAutomation.takeScreenshot()
        assertNotNull(b)
        File(proof, "$name.png").outputStream().use { assertTrue(b!!.compress(Bitmap.CompressFormat.PNG,95,it)) }
        b!!.recycle()
    }
    private val center=KeyEvent.KEYCODE_DPAD_CENTER
    private val left=KeyEvent.KEYCODE_DPAD_LEFT
    private val right=KeyEvent.KEYCODE_DPAD_RIGHT
    private val up=KeyEvent.KEYCODE_DPAD_UP
    private val down=KeyEvent.KEYCODE_DPAD_DOWN
    private val back=KeyEvent.KEYCODE_BACK
    private fun press(code: Int) { inst.sendKeyDownUpSync(code);SystemClock.sleep(130);rule.waitForIdle() }
    private fun observe(m: SemanticsMatcher) = runCatching { rule.onAllNodes(m).fetchSemanticsNodes() }.getOrDefault(emptyList())
    private fun await(m: SemanticsMatcher, timeout: Long=8000)=rule.waitUntil(timeout){observe(m).isNotEmpty()}
    private fun tag(s:String)=hasTestTag(s)
    private fun label(s:String)=hasText(s) and hasClickAction()
    private fun gridFile(f:String)=hasText(f) and hasClickAction()
    private fun row(f:String)=tag("local-file-row-$f")
    private fun action(s:String)=hasContentDescription(s) and hasClickAction()
    private fun currentLabel()=observe(isFocused()).map{
        it.config.getOrNull(SemanticsProperties.TestTag) ?: it.config.getOrNull(SemanticsProperties.Text)?.joinToString { x->x.text } ?: ""
    }.joinToString("|")
    private fun isOn(m:SemanticsMatcher)=observe(m and isFocused()).isNotEmpty()
    private fun on(m:SemanticsMatcher) { await(m and isFocused(), 3500) }
    private fun focus(m:SemanticsMatcher, label: String, scrollDir:Int=down) {
        val tried = HashSet<String>()
        repeat(40) {
            if(isOn(m))return
            val target=observe(m).firstOrNull()?.boundsInRoot?.center
            val src=observe(isFocused()).lastOrNull()
            val f=src?.boundsInRoot?.center
            val choices=if(f==null || target==null) listOf(scrollDir,right,up,left)
                else {
                    val dx=target.x-f.x;val dy=target.y-f.y
                    val h=if(dx>=0) right else left;val v=if(dy>=0) down else up
                    (if(kotlin.math.abs(dy)>40f) listOf(v,h) else listOf(h,v))+listOf(down,right,up,left)
                }
            val key=choices.firstOrNull{tried.add("${currentLabel()}|$f:$it")}
            if(key==null)fail("D-pad stuck reaching $label current=${currentLabel()}")
            press(key!!)
        }
        fail("D-pad not reachable $label current=${currentLabel()}")
    }
    private fun open(m:SemanticsMatcher,label:String,scroll:Int=down) {focus(m,label,scroll);press(center)}
    private fun count(n:Int) { await(hasText("Выбрано: $n"),4000) }
    private fun clear() {rule.waitUntil(4000){observe(hasText("Выбрано:",substring=true)).isEmpty()} }
    private fun held() {
        val t=SystemClock.uptimeMillis()
        val u=inst.uiAutomation
        val source=InputDevice.SOURCE_DPAD;val device=KeyCharacterMap.VIRTUAL_KEYBOARD
        assertTrue(u.injectInputEvent(KeyEvent(t,t,KeyEvent.ACTION_DOWN,center,0,0,device,0,KeyEvent.FLAG_FROM_SYSTEM,source),true))
        SystemClock.sleep(800)
        assertTrue(u.injectInputEvent(KeyEvent(t,SystemClock.uptimeMillis(),KeyEvent.ACTION_UP,center,0,0,device,0,KeyEvent.FLAG_FROM_SYSTEM,source),true))
        rule.waitForIdle();count(1)
    }
    private fun setMode(grid:Boolean) {
        val want=action("Вид: "+if(grid)"сетка" else "список")
        if(observe(want).isNotEmpty())return
        val old=action("Вид: "+if(grid)"список" else "сетка")
        open(old,"view toggle",up);open(label(if(grid)"Сетка" else "Список"),"view menu");await(want)
    }
    private fun entry(dir:File) {
        await(tag("nexus-storage-received"),20000)
        open(tag("nexus-storage-received"),"received tile")
        open(row(dir.name),"disposable folder")
        setMode(false)
    }
    @Test fun realRemoteSelectionEdgesAndDelete() {
        assertEquals(28,Build.VERSION.SDK_INT)
        assertTrue(inst.targetContext.packageManager.hasSystemFeature("android.hardware.type.television"))
        inst.setInTouchMode(false)
        val mode=InstrumentationRegistry.getArguments().getString("phase")?:error("phase")
        val dir=File((rule.activity.application as FileManagerApp).container.transfer.receivedDirectory,"qa78-remote-selection")
        dir.mkdirs()
        val names=(0..12).map { "QA-focus-"+it.toString().padStart(2,'0')+".txt" }
        for(n in names){val f=File(dir,n);if(!f.exists())f.writeText("disposable $n")}
        entry(dir)
        val first=row(names[0]);val second=row(names[1]);val x=action("Отменить выбор");val del=action("Удалить")
        focus(first,"first list-file",up);held();press(left)
        val directX=isOn(x)
        report("phase=$mode uid=${android.os.Process.myUid()} direct_left_toolbar=$directX")
        if(mode=="base") {
            assertFalse("Baseline already had the explicit left edge path",directX)
            press(back);clear();shot("old-left-trap");return
        }
        assertEquals("candidate",mode);assertTrue(directX)
        press(up);on(first);press(right);on(del);press(up);on(first);count(1)
        report("list_left_right_up_exact_return=true")
        press(down);on(second);press(center);count(2);press(right);on(del)
        press(center);await(label("Отмена"));open(label("Отмена"),"cancel dialog")
        count(2);assertTrue(File(dir,names[0]).exists());assertTrue(File(dir,names[1]).exists())
        focus(del,"toolbar after cancel");press(up);on(second);press(left);on(x);press(center)
        clear();on(second);report("cancel_confirmation_preserves_selection_and_files_exact_row=true")
        focus(first,"delete first",up);held();press(down);on(second);press(center);count(2);press(right);on(del);press(center)
        await(label("Удалить навсегда"));open(label("Удалить навсегда"),"confirmed disposable delete")
        rule.waitUntil(12000){!File(dir,names[0]).exists()&&!File(dir,names[1]).exists()}
        assertTrue(File(dir,names[2]).exists());clear()
        report("real_list_deleted_two_only=true");shot("list-after-delete")
        setMode(true);await(gridFile(names[2]))
        // Identify the physical first row from rendered nodes, not a hardcoded column count.
        val visible=names.drop(2).mapNotNull{n->
            val m=gridFile(n);val node=observe(m).firstOrNull()
            if(node!=null&&runCatching{rule.onNode(m).isDisplayed()}.getOrDefault(false)) n to node.boundsInRoot.center else null}
        assertTrue("At least three real grid cells are needed", visible.size>=3)
        val topY=visible.minOf{it.second.y}
        val rowNames=visible.filter{kotlin.math.abs(it.second.y-topY)<55f}.sortedBy{it.second.x}.map{it.first}
        assertTrue("Grid must have three columns on TV: $rowNames",rowNames.size>=3)
        val l=gridFile(rowNames.first());val r=gridFile(rowNames.last());val middle=gridFile(rowNames[rowNames.size/2])
        focus(l,"grid left");held();press(left);on(x);press(up);on(l);press(left);on(x);press(center);clear();on(l)
        focus(middle,"grid middle");held()
        repeat(rowNames.size-rowNames.size/2){press(right)}
        on(del);press(up);on(r);count(1);press(back);clear()
        focus(r,"grid right");held();press(right);on(del);press(center);await(label("Отмена"));open(label("Отмена"),"grid cancel")
        count(1);focus(del,"grid delete after dialog");press(up);on(r);press(back);clear()
        for(n in names.drop(2))assertTrue(File(dir,n).exists())
        report("grid_left_middle_right_edges_and_exact_return=true")
        shot("grid-after-select")
        report("candidate_complete=true")
    }
}
