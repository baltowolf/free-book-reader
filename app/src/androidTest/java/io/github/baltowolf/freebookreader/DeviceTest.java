package io.github.baltowolf.freebookreader;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.webkit.WebView;
import androidx.documentfile.provider.DocumentFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;
import org.json.*;

// Run on a dedicated emulator. This uses only the debug application's sandbox.
public class DeviceTest extends Instrumentation {
  WebView web;
  Library lib;
  ArrayList<String> cases = new ArrayList<>();
  StringBuilder result = new StringBuilder();

  @Override
  public void onCreate(Bundle b) {
    super.onCreate(b);
    start();
  }

  String js(String script) throws Exception {
    LinkedBlockingQueue<String> response = new LinkedBlockingQueue<>();
    runOnMainSync(() -> web.evaluateJavascript(script, response::offer));
    String answer = response.poll(10, TimeUnit.SECONDS);
    if (answer == null) throw new AssertionError("WebView timeout");
    return answer;
  }

  void until(String expression) throws Exception {
    for (int i = 0; i < 80; i++) {
      if ("true".equals(js("!!(" + expression + ")"))) return;
      Thread.sleep(100);
    }
    throw new AssertionError(expression + " / " + js("document.body.innerText.slice(-340)"));
  }

  byte[] bytes(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  byte[] zip(Object... args) throws Exception {
    ByteArrayOutputStream data = new ByteArrayOutputStream();
    try (ZipOutputStream z = new ZipOutputStream(data)) {
      for (int i = 0; i < args.length; i += 2) {
        z.putNextEntry(new ZipEntry((String) args[i]));
        z.write(args[i + 1] instanceof byte[] ? (byte[]) args[i + 1] : bytes((String) args[i + 1]));
        z.closeEntry();
      }
    }
    return data.toByteArray();
  }

  String add(String ext, byte[] content) throws Exception {
    File f = new File(lib.books, "probe." + ext);
    try (OutputStream out = new FileOutputStream(f)) {
      out.write(content);
    }
    cases.add(ext);
    return lib.index(DocumentFile.fromFile(f), "Cases");
  }

  void fixtures() throws Exception {
    String id = add("txt", bytes("Тест\nВторая строка"));
    File dup = new File(lib.books, "second.txt");
    try (OutputStream out = new FileOutputStream(dup)) {
      out.write(bytes("Тест\nВторая строка"));
    }
    if (!id.equals(lib.index(DocumentFile.fromFile(dup), "Cases"))
        || lib.rows.getJSONObject(id).getJSONArray("sources").length() != 2)
      throw new AssertionError("duplicate");
    result.append(" duplicates");
    add("md", bytes("# Тест\n\n**Жирный**"));
    add(
        "fb2",
        bytes(
            "<FictionBook><description><title-info><book-title>Тест</book-title></title-info></description><body><section><title><p>Глава</p></title><p>Тест"
                + " FB2</p></section></body></FictionBook>"));
    add(
        "epub",
        zip(
            "META-INF/container.xml",
            "<container><rootfile full-path='book.opf'/></container>",
            "book.opf",
            "<package><manifest><item id='one' href='a.xhtml'/></manifest><spine><itemref"
                + " idref='one'/></spine></package>",
            "a.xhtml",
            "<h2>Глава</h2><p>Тест EPUB</p>"));
    add(
        "docx",
        zip(
            "word/document.xml",
            "<w:document xmlns:w='urn:w'><w:body><w:p><w:pPr><w:pStyle"
                + " w:val='Heading1'/></w:pPr><w:r><w:t>Тест"
                + " DOCX</w:t></w:r></w:p></w:body></w:document>"));
    add("odt", zip("content.xml", "<document><body><p>Тест ODT</p></body></document>"));
    add("zip", zip("test.txt", "Тест ZIP"));
    add("rtf", bytes("{\\rtf1\\ansi TEST}"));
    add("html", bytes("<p>Тест HTML</p><script>window.unsanitized=true;</script>"));
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    Bitmap bitmap = Bitmap.createBitmap(140, 200, Bitmap.Config.ARGB_8888);
    bitmap.eraseColor(Color.BLUE);
    bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes);
    add("cbz", zip("page.png", bytes.toByteArray()));
    bytes.reset();
    PdfDocument pdf = new PdfDocument();
    try {
      PdfDocument.Page page = pdf.startPage(new PdfDocument.PageInfo.Builder(360, 480, 1).create());
      page.getCanvas().drawText("PDF TEST", 10, 70, new Paint());
      pdf.finishPage(page);
      pdf.writeTo(bytes);
    } finally {
      pdf.close();
    }
    add("pdf", bytes.toByteArray());
    for (File f : Objects.requireNonNull(lib.books.listFiles()))
      if (f.getName().startsWith("extra.")) {
        lib.index(DocumentFile.fromFile(f), "Cases");
        cases.add(f.getName().substring(6));
      }
    lib.save();
    Uri file = Uri.fromFile(new File(lib.dir, "test.zip"));
    Sync.sync(lib, file, false, true);
    lib.rows.remove(id);
    Sync.sync(lib, file, true, false);
    if (!lib.rows.has(id) || lib.rows.getJSONObject(id).getJSONArray("sources").length() == 0)
      throw new AssertionError("Restore");
    result.append(" backup+restore");
  }

  WebView find(View v) {
    if (v instanceof WebView) return (WebView) v;
    if (v instanceof ViewGroup g)
      for (int i = 0; i < g.getChildCount(); i++) {
        WebView child = find(g.getChildAt(i));
        if (child != null) return child;
      }
    return null;
  }

  @Override
  public void onStart() {
    Bundle out = new Bundle();
    try {
      Context c = getTargetContext();
      if (!c.getPackageName().endsWith(".debug")) throw new AssertionError("Debug build only");
      TransferTest.run(c, result);
      DriveTest.run(c, result);
      lib = Library.of(c);
      Sync.disconnect(lib);
      lib.prefs.edit().remove("roots").remove("folders").remove("kids").remove("allFiles").apply();
      lib.rows = new JSONObject();
      lib.rebuildOwners();
      lib.index(DocumentFile.fromFile(new File(lib.books, "Часы прилива.md")), "На устройстве");
      fixtures();
      Activity activity =
          startActivitySync(new Intent(c, Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      runOnMainSync(() -> web = find(activity.getWindow().getDecorView()));
      until("document.querySelector('.book')");
      js("window.q=s=>document.querySelector(s)");
      js("q('nav [aria-label=Ещё]').click();q('.page .row').click()");
      until("q('.sheet h2')?.innerText==='Синхронизация'");
      ReaderApp app = (ReaderApp) c.getApplicationContext();
      lib.prefs.edit().putString("error", "test connection failure").apply();
      app.notifySync();
      until("q('.sheet')?.innerText.includes('test connection failure')");
      lib.prefs
          .edit()
          .remove("error")
          .putString("cloud", DriveSync.TARGET)
          .putBoolean("pendingSync", true)
          .putLong("lastPeriodic", System.currentTimeMillis())
          .putInt("driveDevices", 2)
          .putInt("driveReceived", 3)
          .putInt("driveSent", 1)
          .putLong("last", System.currentTimeMillis())
          .apply();
      app.notifySync();
      until(
          "q('.sheet')?.innerText.includes('Получено книг · 3') &&"
              + " q('.auto-status')?.innerText.includes('Изменения ожидают отправки') &&"
              + " q('.auto-status').innerText.includes('15 мин') &&"
              + " q('.sheet').innerText.includes('Отправлено · 1') &&"
              + " !q('.sheet').innerText.includes('test connection failure')");
      Sync.disconnect(lib);
      app.notifySync();
      until("q('.sheet')?.innerText.includes('Подключите один способ')");
      js("window.reader.back();q('nav [aria-label=Библиотека]').click()");
      result.append(" background-status");
      for (String ext : cases) {
        String choose =
            "Array.from(document.querySelectorAll('.book')).find(el=>!el.innerText.includes('Часы"
                + " прилива')&&el.querySelector('.details small').innerText.startsWith('"
                + ext.toUpperCase(Locale.ROOT)
                + " '))";
        until(choose);
        js(choose + ".click()");
        if (ext.equals("rar")) {
          until("q('.sheet .row')");
          js("q('.sheet .row').click()");
        }
        until("q('#number')?.innerText.includes('/')");
        if (Arrays.asList("pdf", "djvu", "cbz", "cbr").contains(ext))
          until("q('#paper canvas')?.width>0");
        else until("q('#paper').innerText.trim().length>0 && !window.unsanitized");
        if (ext.equals("pdf") || ext.equals("djvu")) {
          until("q('.text-overlay span')");
          String term = ext.equals("pdf") ? "PDF" : "DjVu";
          js(
              "q('[aria-label=Найти]').click();q('#f-query').value='"
                  + term
                  + "';q('.sheet .primary').click()");
          until("q('#found button')");
          js("q('#found button').click()");
          until("q('.hit')&&q('.facsimile canvas')&&CSS.highlights.get('focus')?.size");
          js(
              "q('.hit [aria-label=Закрыть]').click();(()=>{const s=getSelection(),r=new"
                  + " Range(),n=q('.text-overlay"
                  + " span').firstChild;r.selectNodeContents(n);s.removeAllRanges();s.addRange(r)})()");
          until("!q('#selection').hidden");
          js("q('[aria-label=Цитата]').click();q('.sheet .primary').click()");
          until("CSS.highlights.get('c0').size>0");
          js("window.reader.back()");
          until(choose);
          js(choose + ".click()");
          until("q('.text-overlay span')&&CSS.highlights.get('c0')?.size>0");
          result.append(" layer-search+annotation");
        }
        result.append(" ").append(ext);
        js("window.reader.back()");
        until("q('#reading').hidden");
      }
      js(
          "Array.from(document.querySelectorAll('.book')).find(el=>el.innerText.includes('Часы"
              + " прилива')).click()");
      until("q('#number')?.innerText.includes('/')");
      js("q('#seek').value=1;q('#seek').dispatchEvent(new Event('input'))");
      until("q('#number').innerText.startsWith('2 /')");
      js("q('button[aria-label=Закладка]').click();q('button[aria-label=Миниатюры]').click()");
      until("q('.tile .mini')");
      js("window.reader.back();window.reader.back();q('.hero').click()");
      until("q('#number')?.innerText.startsWith('2 /')");
      result.append(" pagination+previews+resume");
      js(
          "(()=>{const v=q('#viewport'),x=v.getBoundingClientRect().left+6;const touch=y=>new"
              + " Touch({identifier:1,target:v,clientX:x,clientY:y});v.dispatchEvent(new"
              + " TouchEvent('touchstart',{touches:[touch(200)]}));v.dispatchEvent(new"
              + " TouchEvent('touchmove',{touches:[touch(140)],cancelable:true}));v.dispatchEvent(new"
              + " TouchEvent('touchend',{changedTouches:[touch(140)]}))})()");
      until("q('#toast').innerText.includes('Яркость')");
      result.append(" brightness");
      js(
          "q('button[aria-label=Найти]').click();q('#f-query').value='бухт';q('.sheet"
              + " .primary').click()");
      until("q('#found button')");
      js("q('#found button').click()");
      until("q('.hit')");
      result.append(" search");
      js("q('.hit [aria-label=Закрыть]').click();q('button[aria-label=Миниатюры]').click()");
      until("document.querySelectorAll('.mini').length>1");
      until(
          "Array.from(document.querySelectorAll('.mini')).every(el=>Math.round(el.scrollWidth/el.clientWidth)===+q('#seek').max+1)");
      js("window.reader.back();q('button[aria-label=\\\"Настройки чтения\\\"]').click()");
      until("q('#f-size')");
      js(
          "q('#f-size').value=26;q('#f-size').dispatchEvent(new"
              + " Event('input'));window.reader.back()");
      // Page count depends on the display. Check it against the actual column layout.
      until(
          "getComputedStyle(q('#paper')).fontSize==='26px'&&+q('#seek').max>=1"
              + "&&Math.round(q('#paper').scrollWidth/q('#paper').clientWidth)===+q('#seek').max+1");
      result.append(" preview-layout+font");
      js(
          "const s=getSelection(),r=new Range(),n=q('#paper"
              + " p').firstChild;r.setStart(n,0);r.setEnd(n,5);s.removeAllRanges();s.addRange(r)");
      until("!q('#selection').hidden");
      js(
          "q('[aria-label=Цитата]').click();q('#comment').value='test';q('.sheet"
              + " .primary').click()");
      until("CSS.highlights.get('c0').size>0");
      result.append(" quote+note");
      runOnMainSync(() -> activity.setRequestedOrientation(0));
      until("innerWidth>innerHeight");
      Thread.sleep(450);
      until("q('#paper').innerText.includes('бухт')&&q('#number').innerText.includes('/')");
      runOnMainSync(() -> activity.setRequestedOrientation(1));
      until("innerHeight>innerWidth");
      result.append(" rotation");
      Thread.sleep(500);
      js("window.reader.back();q('[aria-label=\\\"Вид и сортировка\\\"]').click()");
      for (int view = 0; view < 4; view++) {
        js("document.querySelectorAll('.views button')[" + view + "].click()");
        until("q('#list').classList.contains('view" + view + "')");
      }
      js(
          "window.reader.back();q('[aria-label=Поиск]').click();q('#query').value='pdf';q('#query').dispatchEvent(new"
              + " Event('input'))");
      until("q('.cover.actual img')?.naturalWidth>0");
      result.append(" jpeg-cover");
      js("q('#query').value='прилива';q('#query').dispatchEvent(new" + " Event('input'))");
      until("document.querySelectorAll('.book').length===1");
      js("q('.card .round').click();q('.sheet .flex button[aria-label=Избранное]').click()");
      until("q('.sheet .flex button[aria-label=Избранное]').classList.contains('accent')");
      js(
          "window.tap=t=>Array.from(document.querySelectorAll('.sheet"
              + " button')).find(e=>e.innerText.startsWith(t)).click();tap('Коллекции');q('#f-new').value='Family';q('.sheet"
              + " .primary').click()");
      js("q('nav [aria-label=Полки]').click();q('.page .row').click()");
      until("q('.sheet').innerText.includes('Family')");
      js("tap('Family')");
      until("q('#list .book').innerText.includes('Часы')");
      result.append(" views+filters+collections");
      js("q('#list .book').click()");
      until("q('#number')?.innerText.includes('/')");
      js(
          "(()=>{const sel=getSelection(),rg=new Range();rg.selectNodeContents(q('#paper"
              + " h1'));sel.removeAllRanges();sel.addRange(rg)})()");
      until("!q('#selection').hidden");
      js(
          "q('[aria-label=Словарь]').click();q('#comment').value='dictionary test';q('.sheet"
              + " .primary').click();window.reader.back();q('nav"
              + " [aria-label=Записи]').click();q('[aria-label=Словарь]').click()");
      until("q('#entries').innerText.includes('dictionary test')");
      js(
          "q('#records-query').value='DICTIONARY';q('#records-query').dispatchEvent(new"
              + " Event('input'))");
      until("document.querySelectorAll('#entries .entry').length===1");
      js(
          "q('.entry button').click();q('#comment').value='edited word';q('.sheet"
              + " .primary').click()");
      until("q('#entries').innerText.includes('edited word')");
      result.append(" dictionary+edit");
      js(
          "q('nav"
              + " [aria-label=Полки]').click();Array.from(document.querySelectorAll('.row')).find(e=>e.innerText.startsWith('Детская"
              + " полка')).click();tap('Family')");
      until("!q('nav')&&document.querySelectorAll('.book').length===1");
      js(
          "window.reader.back();q('#f-answer').value=String(parseInt(q('.sheet"
              + " label').innerText)+17);q('.sheet .primary').click()");
      until("q('nav')");
      result.append(" kids");
      if (Build.VERSION.SDK_INT >= 29) {
        WebView previous = web;
        boolean[] terminated = {false};
        runOnMainSync(
            () -> {
              android.webkit.WebViewRenderProcess renderer = previous.getWebViewRenderProcess();
              terminated[0] = renderer != null && renderer.terminate();
            });
        if (!terminated[0]) throw new AssertionError("renderer termination");
        for (int i = 0; i < 100; i++) {
          runOnMainSync(() -> web = find(activity.getWindow().getDecorView()));
          if (web != null && web != previous) break;
          Thread.sleep(100);
        }
        if (web == null || web == previous) throw new AssertionError("renderer recovery");
        until("document.querySelector('nav') && document.querySelectorAll('.book').length>1");
        result.append(" renderer-recovery");
        until("window.reader.canRelease()");
        WebView restored = web;
        runOnMainSync(() -> activity.moveTaskToBack(true));
        for (int i = 0; i < 80; i++) {
          runOnMainSync(() -> web = find(activity.getWindow().getDecorView()));
          if (web == null) break;
          Thread.sleep(100);
        }
        ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
        c.getSystemService(ActivityManager.class).getMemoryInfo(info);
        if (info.totalMem <= 3L * 1024 * 1024 * 1024 && web != null)
          throw new AssertionError("idle WebView retained");
        boolean unloaded = web == null;
        runOnMainSync(() -> app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND));
        result.append(" background-trim");
        runOnMainSync(
            () ->
                activity.startActivity(
                    new Intent(activity, Main.class)
                        .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)));
        for (int i = 0; i < 90; i++) {
          runOnMainSync(() -> web = find(activity.getWindow().getDecorView()));
          if (web != null && (!unloaded || web != restored)) break;
          Thread.sleep(100);
        }
        if (web == null) throw new AssertionError("no WebView after resume");
        until("document.querySelectorAll('.book').length>1");
        result.append(unloaded ? " idle-release+resume" : " normal-resume");
      }
      out.putString("stream", "\nPASS" + result + "\n");
      finish(Activity.RESULT_OK, out);
    } catch (Throwable e) {
      out.putString(
          "stream", "\nFAILED after" + result + "\n" + android.util.Log.getStackTraceString(e));
      finish(Activity.RESULT_CANCELED, out);
    }
  }
}
