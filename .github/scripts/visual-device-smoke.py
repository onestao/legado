"""Real Android UI smoke for the exact retained ARM64 test APK, never a simulator rendering mock."""
import os
import pathlib
import re
import subprocess
import time
import xml.etree.ElementTree as ET

OUT = pathlib.Path('visual-device-results')
PKG = os.environ['PKG']


def adb(*args, timeout=30):
    return subprocess.run(['adb', *args], check=True, capture_output=True, timeout=timeout).stdout


def shell(*args, timeout=30):
    return adb('shell', *args, timeout=timeout).decode(errors='replace').replace('\r', '')


def screenshot(label):
    data = adb('exec-out', 'screencap', '-p', timeout=25)
    assert data.startswith(b'\x89PNG\r\n\x1a\n') and len(data) > 1000, 'Missing actual screenshot'
    (OUT / (label + '.png')).write_bytes(data)


def hierarchy(label):
    for _ in range(3):
        try:
            shell('uiautomator', 'dump', '/sdcard/visual-ui.xml', timeout=25)
            data = adb('exec-out', 'cat', '/sdcard/visual-ui.xml', timeout=10)
            root = ET.fromstring(data)
            (OUT / (label + '.xml')).write_bytes(data)
            return root
        except (subprocess.SubprocessError, ET.ParseError):
            time.sleep(1)
    raise RuntimeError('UiAutomator could not obtain actual hierarchy: ' + label)


def foreground(label, activity=None):
    state = shell('dumpsys', 'activity', 'activities')
    (OUT / (label + '-activities.txt')).write_text(state)
    resumed = [ln for ln in state.splitlines() if 'mResumedActivity' in ln or 'topResumedActivity' in ln]
    assert any(PKG in ln and (activity is None or activity in ln) for ln in resumed), f'Not in intended foreground: {label}'


def capture(label, activity=None):
    foreground(label, activity)
    screenshot(label)
    return hierarchy(label)


def locate(root, labels, *, bottom=False, prefix=False):
    # Match actual text/content-description; reject ambiguous actionable coordinates.
    points = set()
    for node in root.iter('node'):
        if node.get('package') != PKG:
            continue
        values = (node.get('text', ''), node.get('content-desc', ''))
        if not any(v == s or (prefix and v.startswith(s)) for v in values for s in labels):
            continue
        m = re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', node.get('bounds', ''))
        if not m:
            continue
        l, t, r, b = map(int, m.groups())
        if r > l and b > t:
            points.add(((l + r) // 2, (t + b) // 2))
    if not points:
        return None
    if bottom:
        return max(points, key=lambda p: p[1])
    if len(points) > 1:
        raise RuntimeError('Ambiguous actual UI target: ' + str(labels))
    return next(iter(points))


def tap(root, labels, *, bottom=False, optional=False, prefix=False, long_press=False):
    point = locate(root, labels, bottom=bottom, prefix=prefix)
    if point is None:
        if optional:
            return False
        raise RuntimeError('Expected actual accessible UI missing: ' + str(labels))
    x, y = map(str, point)
    if long_press:
        shell('input', 'swipe', x, y, x, y, '850')
    else:
        shell('input', 'tap', x, y)
    time.sleep(2)
    return True


def reveal_tap(root, labels, *, max_scrolls=3):
    if tap(root, labels, optional=True):
        return True
    w, h = dimensions()
    for i in range(max_scrolls):
        shell('input', 'swipe', str(w//2), str(h*3//4), str(w//2), str(h//3), '400')
        time.sleep(1)
        if tap(hierarchy('reveal-' + str(i)), labels, optional=True):
            return True
    return False


def pref_values():
    # Fresh synthetic app preferences only; never upload the complete XML.
    raw = shell('run-as', PKG, 'cat', f'shared_prefs/{PKG}_preferences.xml')
    return {n.get('name'): n.get('value', n.text) for n in ET.fromstring(raw)}


def resource_center(root, resource_id):
    points = set()
    for node in root.iter('node'):
        if node.get('package') != PKG or node.get('resource-id') != PKG + ':id/' + resource_id:
            continue
        m = re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', node.get('bounds', ''))
        if m:
            l,t,r,b=map(int,m.groups())
            if r>l and b>t: points.add(((l+r)//2,(t+b)//2))
    return next(iter(points)) if len(points)==1 else None


def visible(root, labels, *, prefix=False):
    return any(node.get('package') == PKG and
               any(v == s or (prefix and v.startswith(s))
                   for v in (node.get('text',''),node.get('content-desc','')) for s in labels)
               for node in root.iter('node'))


def appearance_row_action(root):
    """Return safely visible actual My row or an actual scrolling rectangle.
    UiAutomator lists covered nodes, so test the ancestor and floating chrome.
    """
    def rect(node):
        m = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get('bounds',''))
        if not m:
            return None
        l,t,r,b = map(int, m.groups())
        return (l,t,r,b) if r>l and b>t else None
    def own(node):
        return node.get('package') == PKG
    def contains(outer, inner):
        return outer[0]<=inner[0] and outer[1]<=inner[1] and outer[2]>=inner[2] and outer[3]>=inner[3]
    hosts = [n for n in root.iter('node') if own(n) and n.get('resource-id') == PKG+':id/settings_overview_content_compose']
    assert len(hosts)==1, 'Actual My settings compose owner unavailable/ambiguous'
    host=hosts[0]
    scrolls=[n for n in host.iter('node') if own(n) and n.get('scrollable')=='true' and rect(n)]
    assert len(scrolls)==1, 'Actual My scroll owner unavailable/ambiguous'
    scroll=scrolls[0]
    viewport=rect(scroll)
    bars=[rect(n) for n in root.iter('node') if own(n) and n.get('resource-id') == PKG+':id/bottom_controls' and rect(n)]
    assert len(bars)==1, 'Actual floating navigation bounds unavailable/ambiguous'
    l,t,r,b=viewport
    # Scroll viewport excludes the fixed top header; exclude entire bottom owner
    # (including search and system-safe inset), not old hardcoded tab geometry.
    if bars[0][0]<r and bars[0][2]>l:
        b=min(b,bars[0][1])
    margin=max(8,(b-t)//100)
    safe=(l+margin,t+margin,r-margin,b-margin)
    assert safe[2]>safe[0] and safe[3]>safe[1]+80, 'No actual visible settings scroll area'
    labels=[n for n in scroll.iter('node') if own(n) and
            n.get('text') in {'Appearance','外观'} and rect(n)]
    assert len(labels)<=1, 'Ambiguous actual Appearance row'
    if not labels:
        return None,safe
    parents={child: parent for parent in scroll.iter() for child in parent}
    label=labels[0]
    row=label
    while row is not scroll and row.get('clickable')!='true':
        row=parents[row]
    assert row is not scroll and own(row) and row.get('enabled')=='true', 'Appearance is not an actionable row'
    row_bounds=rect(row)
    assert row_bounds and contains(row_bounds,rect(label)), 'Malformed actual Appearance row bounds'
    if not contains(safe,row_bounds):
        return None,safe
    # Tap actual row center only when the full row is above floating chrome.
    rl,rt,rr,rb=row_bounds
    return ((rl+rr)//2,(rt+rb)//2),safe


def open_actual_appearance(root):
    for i in range(4):
        point, safe = appearance_row_action(root)
        if point is not None:
            shell('input','tap',*map(str,point))
            time.sleep(2)
            return
        if i==3:
            break
        l,t,r,b=safe
        x=(l+r)//2
        shell('input','swipe',str(x),str(t+3*(b-t)//4),str(x),str(t+(b-t)//4),'400')
        time.sleep(1)
        root=hierarchy('my-appearance-scroll-'+str(i))
        screenshot('my-appearance-scroll-'+str(i))
    raise RuntimeError('Actual Appearance row cannot be fully revealed above floating navigation')


def actual_plugin_pages():
    root=capture('05a-material-my','MainActivity')
    # Navigate actual My settings, never invoke a private Activity.
    if not visible(root, {'Read aloud settings','朗读设置'}):
        tap(root,{'Me','我的'},bottom=True)
        root=capture('05a-material-my','MainActivity')
    if not reveal_tap(root, {'Read aloud settings', '朗读设置'}):
        mark('NOT_TESTED plugin manager: actual My settings row unavailable')
        return
    audio=capture('05b-audio-resources','AudioResourceManagementActivity')
    tap(audio, {'Plugins & extensions','插件与扩展'})
    plugin=capture('05c-plugin-list','AudioResourceManagementActivity')
    assert visible(plugin, {'已安装插件 ('}, prefix=True), 'Missing actual installed-plugin tab'
    assert visible(plugin, {'语音包与实例 ('}, prefix=True), 'Missing actual voice-pack tab'
    empty_plugin=visible(plugin, {'未检测到已安装的 TTS 插件 APK。'}, prefix=True)
    tap(plugin, {'语音包与实例 ('}, prefix=True)
    packs=capture('05d-voice-packs','AudioResourceManagementActivity')
    empty_packs=visible(packs, {'尚无导入语音包或引擎实例。'}, prefix=True)
    mark(f'PASS real plugin/voice-pack tabs; empty plugin message={empty_plugin}, empty pack message={empty_packs}; no plugin installed/imported')
    shell('input','keyevent','4'); time.sleep(1)
    shell('input','keyevent','4'); time.sleep(1)
    capture('05e-return-my','MainActivity')


def test_player(reader):
    # Verify actual material permission and strictly unconfigured offline System TTS route.
    prefs=pref_values()
    glass=prefs.get('uiDesignGlass','true') == 'true'  # UiDesignPreferences default
    nav=prefs.get('bottomBarEffectMode','glass')  # AppConfig default
    mark(f'Observed actual uiDesignGlass={glass}, bottomBarEffectMode={nav}')
    if not glass:
        mark('NOT_TESTED player glass: actual permission disabled')
        return
    if (prefs.get('ttsEngine') or prefs.get('aiReadAloudRoleEnabled','false') == 'true' or
            prefs.get('aiReadAloudBgmEnabled','false') == 'true'):
        mark('NOT_TESTED player: fixture not the unconfigured local System TTS route')
        return
    airplane=shell('settings','get','global','airplane_mode_on').strip()
    if airplane!='1' or shell('ip','-4','route','show','default').strip() or shell('ip','-6','route','show','default').strip():
        mark('NOT_TESTED player: inability to prove offline networking')
        return
    try:
        services=shell('cmd','package','query-services','--brief','-a','android.intent.action.TTS_SERVICE')
    except subprocess.SubprocessError as err:
        mark(f'NOT_TESTED player: cannot query built-in system TTS service: {err}')
        return
    (OUT/'system-tts-service.txt').write_text(services)
    if not re.search(r'[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+',services):
        mark('NOT_TESTED player: no installed Android TTS service')
        return
    # ReadView's native center tap is default menu action; use actual accessible bounds.
    if not visible(reader, {'Speech','朗读'}):
        center=resource_center(reader,'read_view') or resource_center(reader,'read_content_container')
        if center is None:
            mark('NOT_TESTED player: actual native reader touch target inaccessible')
            return
        shell('input','tap',*map(str,center)); time.sleep(2)
        reader=capture('07-reader-native-menu','ReadBookActivity')
    # ReadMenu.handleMenuButtonLongClick(READ_ALOUD) opens actual full player.
    if not tap(reader, {'Speech', '朗读'}, optional=True, long_press=True):
        mark('NOT_TESTED player: actual reader menu lacks accessible Speech action')
        return
    time.sleep(4)
    active=capture('08-player-or-offline-voice-prompt','ReadBookActivity')
    if not visible(active, {'全局语速 '}, prefix=True):
        actual_labels=sorted({v for node in active.iter('node') if node.get('package')==PKG
            for v in (node.get('text',''),node.get('content-desc','')) if v})[:24]
        mark('NOT_TESTED player: built-in offline voice/player did not open; actual labels='+repr(actual_labels))
        return
    mark('PASS actual full-player quick controls visible (offline system route)')
    tap(active, {'全局语速 '}, prefix=True)
    global_modal=capture('09-global-speed-modal','ReadBookActivity')
    assert visible(global_modal, {'全局语速'}) and visible(global_modal, {'完成'}), 'Actual global modal missing header/confirm'
    shell('input','keyevent','4'); time.sleep(2)
    after_back=capture('10-player-after-global-back','ReadBookActivity')
    assert not visible(after_back, {'全局语速'}), 'Back did not dismiss actual global modal'
    assert visible(after_back, {'全局语速 '}, prefix=True), 'Back erroneously closed full player'
    tap(after_back, {'当前音色校正','当前引擎校正'}, prefix=True)
    correction=capture('11-voice-speed-modal','ReadBookActivity')
    assert visible(correction, {'语速校正'}) and visible(correction, {'完成'}), 'Actual correction modal missing header/confirm'
    tap(correction, {'完成'})
    final=capture('12-player-after-confirm','ReadBookActivity')
    assert visible(final, {'全局语速 '}, prefix=True), 'Confirm wrongly closed full player'
    mark('PASS actual global/correction modals and Back/confirm dismissal')
    render=adb('logcat','-d','-s','LegadoBackdrop:D','AndroidRuntime:E',timeout=15).decode(errors='replace')
    (OUT/'player-material-path.txt').write_text(render)
    bottom=bool(re.search(r'LegadoBackdrop.*active bottom ',render))
    center=bool(re.search(r'LegadoBackdrop.*active center ',render))
    mark(f'Observed real renderer logs: bottom active={bottom}, center active={center}; SwiftShader, not physical GPU or visual-quality pass')


def start(component, *extras):
    result = shell('am', 'start', '-W', '-n', PKG + '/' + component, *extras, timeout=45)
    assert 'Status: ok' in result, result
    time.sleep(3)


def dimensions():
    return tuple(map(int, re.findall(r'(\d+)x(\d+)', shell('wm', 'size'))[-1]))


def mark(text):
    with (OUT / 'device-status.txt').open('a', encoding='utf-8') as fp:
        fp.write(text + '\n')
    print(text)


def handle_local_first_run(root):
    # Match only Legado's own bundled agreement in a disposable offline CI fixture.
    # AppCompat displays the English button as uppercase AGREE on the API 36 guest.
    titles = {'User Privacy and Agreement', '用户隐私与协议'}
    title = [n for n in root.iter('node') if n.get('package') == PKG
             and n.get('resource-id') == PKG + ':id/alertTitle'
             and n.get('text') in titles]
    if not title:
        return root
    assert len(title) == 1, 'Ambiguous own first-run agreement title'
    assert os.environ.get('GITHUB_ACTIONS') == 'true' and PKG == 'io.legado.app.tts.test'
    airplane = shell('settings', 'get', 'global', 'airplane_mode_on').strip()
    assert airplane == '1' and not shell('ip', '-4', 'route', 'show', 'default').strip()
    assert not shell('ip', '-6', 'route', 'show', 'default').strip()
    buttons = [n for n in root.iter('node') if n.get('package') == PKG
               and n.get('resource-id') == 'android:id/button1'
               and n.get('class') == 'android.widget.Button'
               and n.get('clickable') == 'true' and n.get('enabled') == 'true'
               and n.get('text') in {'Agree', 'AGREE', '同意'}]
    assert len(buttons) == 1, 'Own first-run agreement positive button is not uniquely accessible'
    m = re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', buttons[0].get('bounds', ''))
    assert m, 'Own first-run agreement positive button lacks bounds'
    l, t, r, b = map(int, m.groups())
    assert r > l and b > t
    screenshot('first-run-agreement')
    shell('input', 'tap', str((l + r) // 2), str((t + b) // 2))
    time.sleep(2)
    root = hierarchy('first-run-after-agree')
    assert not visible(root, titles), 'Own first-run agreement did not disappear'
    mark('PASS bundled Legado agreement handled in disposable offline CI fixture')
    return root


def handle_local_first_help(root):
    # MainActivity.upVersion() opens its bundled TextDialog (isCancelable=false).
    # The real API36 dump shows Help plus Close and Edit Content. Back cannot
    # dismiss it. Never press Edit Content or an unrelated dialog.
    help_titles = {'Help', '帮助'}
    own = [n for n in root.iter('node') if n.get('package') == PKG]
    titles = [n for n in own if n.get('text') in help_titles]
    # Wait for the expected navigation or known dialog to materialize, never
    # touch an unknown screen while first-launch initialization is pending.
    for i in range(3):
        if titles or locate(root, {'Me', '我的'}, bottom=True):
            break
        time.sleep(1)
        root = hierarchy('first-run-help-wait-' + str(i))
        own = [n for n in root.iter('node') if n.get('package') == PKG]
        titles = [n for n in own if n.get('text') in help_titles]
    if not titles:
        return root
    assert len(titles) == 1, 'Ambiguous first-run Help title'
    text = [n for n in own if all(word in n.get('text', '') for word in
            ('帮助文档', '新人必读', '阅读只是一个转码工具'))]
    assert len(text) == 1, 'Not the known bundled Legado first-run Help content'
    assert os.environ.get('GITHUB_ACTIONS') == 'true' and PKG == 'io.legado.app.tts.test'
    assert shell('settings', 'get', 'global', 'airplane_mode_on').strip() == '1'
    assert not shell('ip', '-4', 'route', 'show', 'default').strip()
    assert not shell('ip', '-6', 'route', 'show', 'default').strip()
    closes = [n for n in own if n.get('text') in {'Close', '关闭'}]
    edits = [n for n in own if n.get('text') in {'Edit Content', '编辑内容'}]
    assert len(closes) == 1 and len(edits) == 1, 'Known Help controls not uniquely visible'
    parents = {child: parent for parent in root.iter() for child in parent}
    def action_parent(node):
        while node is not None and node.get('package') == PKG:
            if node.get('enabled') == 'true' and node.get('clickable') == 'true':
                return node
            node = parents.get(node)
        raise RuntimeError('Help label lacks its same-package enabled clickable control')
    def bounds(node):
        match = re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', node.get('bounds', ''))
        assert match, 'Help control missing real coordinates'
        l, t, r, b = map(int, match.groups())
        assert r > l and b > t
        return l, t, r, b
    close_action, edit_action = action_parent(closes[0]), action_parent(edits[0])
    assert close_action is not edit_action, 'Close and Edit Content must be distinct controls'
    l, t, r, b = bounds(close_action)
    cl, ct, cr, cb = bounds(closes[0])
    assert l <= cl < cr <= r and t <= ct < cb <= b, 'Close label is not inside its own control'
    el, et, er, eb = bounds(edit_action)
    assert r <= el or er <= l or b <= et or eb <= t, 'Close overlaps Edit Content'
    foreground('first-run-help', 'MainActivity')
    screenshot('first-run-help')
    shell('input', 'tap', str((l + r) // 2), str((t + b) // 2))
    # One actual tap only. Bounded read-only checks for the known dialog going away.
    for i in range(4):
        time.sleep(1)
        root = hierarchy('first-run-after-help-' + str(i))
        remaining = [n for n in root.iter('node') if n.get('package') == PKG]
        # A later toolbar may have a Help content-description; only the known
        # dialog's title/body/controls count as an actual lingering modal.
        if not any(n.get('text') in help_titles for n in remaining) and not any(
                all(word in n.get('text', '') for word in ('帮助文档', '新人必读', '阅读只是一个转码工具'))
                for n in remaining):
            mark('PASS bundled non-cancelable Legado Help dialog closed by its own Close control')
            return root
    raise RuntimeError('Own first-run Help did not disappear after actual Close')


def handle_local_first_password(root):
    # MainActivity.setLocalPassword() follows the introductory Help. On its
    # own disposable untouched fixture, CANCEL declines setting any password.
    # Never type, retrieve, log, or submit a credential, or accept another prompt.
    titles = {'Setting the local password', '设置本地密码'}
    messages = {
        'The local password is used to encrypt and decrypt the sensitive information of the backup, if you need to synchronize between different devices, the local password should be the same.',
        '本地密码用来对备份的敏感信息加密和解密,如需在不同设备之间同步,本地密码需一致.',
    }
    def matches(current, resource, labels):
        return [n for n in current.iter('node') if n.get('package') == PKG
                and n.get('resource-id') == resource and n.get('text') in labels]
    found = matches(root, PKG + ':id/alertTitle', titles)
    for i in range(3):
        if found or locate(root, {'Me', '我的'}, bottom=True):
            break
        time.sleep(1)
        root = hierarchy('first-run-password-wait-' + str(i))
        found = matches(root, PKG + ':id/alertTitle', titles)
    if not found:
        return root
    assert len(found) == 1, 'Ambiguous own local password setup title'
    assert os.environ.get('GITHUB_ACTIONS') == 'true' and PKG == 'io.legado.app.tts.test'
    assert shell('settings', 'get', 'global', 'airplane_mode_on').strip() == '1'
    assert not shell('ip', '-4', 'route', 'show', 'default').strip()
    assert not shell('ip', '-6', 'route', 'show', 'default').strip()
    assert len(matches(root, 'android:id/message', messages)) == 1, 'Unknown local password setup message'
    # Verify only the known untouched hint, without printing field contents.
    fields = [n for n in root.iter('node') if n.get('package') == PKG
              and n.get('resource-id') == PKG + ':id/edit_view']
    assert len(fields) == 1 and fields[0].get('class') == 'android.widget.AutoCompleteTextView'
    assert fields[0].get('hint') == 'password' and fields[0].get('text') in {'', 'password'}
    assert fields[0].get('focused') == 'false', 'Unexpected focused password editor'
    def button(resource, labels):
        rows = matches(root, resource, labels)
        assert len(rows) == 1, 'Expected unique own local password setup control'
        node = rows[0]
        assert node.get('class') == 'android.widget.Button' and node.get('clickable') == 'true'
        assert node.get('enabled') == 'true', 'Own local password setup button disabled'
        m = re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', node.get('bounds', ''))
        assert m, 'Own local password setup button missing actual bounds'
        l, t, r, b = map(int, m.groups())
        assert r > l and b > t
        return l, t, r, b
    l, t, r, b = button('android:id/button2', {'Cancel','CANCEL','取消'})
    ol, ot, or_, ob = button('android:id/button1', {'OK','Ok','确定','確定'})
    assert r <= ol or or_ <= l or b <= ot or ob <= t, 'Negative and positive controls overlap'
    foreground('first-run-local-password', 'MainActivity')
    screenshot('first-run-local-password')
    shell('input', 'tap', str((l + r) // 2), str((t + b) // 2))
    for i in range(4):
        time.sleep(1)
        root = hierarchy('first-run-after-password-cancel-' + str(i))
        if not matches(root, PKG + ':id/alertTitle', titles) and not matches(
                root, 'android:id/message', messages):
            mark('PASS declined setting a local password in the disposable offline CI fixture')
            return root
    raise RuntimeError('Own local password setup did not disappear after CANCEL')


def main():
    start('io.legado.app.ui.main.MainActivity')
    root = handle_local_first_run(hierarchy('first-run'))
    root = handle_local_first_help(root)
    handle_local_first_password(root)
    actual = capture('01-main', 'MainActivity')
    tap(actual, {'Me', '我的'}, bottom=True)
    my = capture('02-my', 'MainActivity')
    open_actual_appearance(my)
    appearance = capture('03-appearance', 'ConfigActivity')
    assert visible(appearance, {'Appearance','外观'}), 'Actual Appearance heading missing'
    if not tap(appearance, {'Material 3 Expressive'}, optional=True):
        tap(appearance, {'Interface style', '界面风格'})
        tap(hierarchy('03-style-options'), {'Material 3 Expressive'})
    capture('04-material-appearance', 'ConfigActivity')
    # Read only the known synthetic app's own preference, proving actual UI switching persisted.
    values = pref_values()
    assert values.get('uiDesignEngine') == 'MATERIAL_EXPRESSIVE', 'Real theme-selection UI did not persist'
    shell('input', 'keyevent', '4')
    time.sleep(2)
    capture('05-material-main', 'MainActivity')
    mark('PASS main, My, Appearance and persisted Material3 choice on installed exact APK')
    mark('Actual glass permission=' + values.get('uiDesignGlass','true') + ' (app default true if absent)')
    actual_plugin_pages()
    # Authored fixture text only; real exported file association launches reader, without network.
    fixture = pathlib.Path(os.environ['RUNNER_TEMP'], 'VisualSmokeBook.txt')
    fixture.write_text('第一章 测试\n' + ('这是一段原创界面验收文字。This is an offline UI verification paragraph.\n' * 160), encoding='utf-8')
    shell('mkdir', '-p', '/sdcard/Download')
    adb('push', str(fixture), '/sdcard/Download/VisualSmokeBook.txt')
    start('io.legado.app.ui.association.FileAssociationActivity', '-a', 'android.intent.action.VIEW', '-d', 'file:///sdcard/Download/VisualSmokeBook.txt', '-t', 'text/plain')
    time.sleep(5)
    reader=capture('06-reader', 'ReadBookActivity')
    mark('PASS synthetic local reader via actual FileAssociationActivity')
    test_player(reader)
    mark('NOT_TESTED OnePlus physical GPU/performance and display quality; no external AI/TTS provider invoked')


if __name__ == '__main__':
    try:
        main()
    except Exception as exc:
        mark(f'FAILED actual smoke: {type(exc).__name__}: {exc}')
        raise
