package hotwire.ui;

import arc.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.scene.style.*;
import arc.scene.ui.*;
import arc.scene.ui.CheckBox.*;
import arc.scene.ui.ImageButton.*;
import arc.scene.ui.ScrollPane.*;
import arc.scene.ui.TextButton.*;
import arc.scene.ui.TextField.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.ctype.*;
import mindustry.gen.*;
import mindustry.mod.*;
import mindustry.mod.Mods.*;
import mindustry.ui.*;
import mindustry.ui.dialogs.*;

import hotwire.core.*;
import hotwire.core.HotwireEngine.*;

/**
 * HotWire v1.0 4-tab live mod manager dialog (Matte Black &amp; Emerald design system).
 * Uses targeted inner-list updates and live Labels so search inputs never lose focus
 * and scroll positions stay steady across live toggles, filter switches, and sorts.
 */
public final class HotwireDialog extends BaseDialog{

    // Surfaces (Matte Zinc)
    private static final Color BG_WINDOW = Color.valueOf("09090b");
    private static final Color BG_SURFACE = Color.valueOf("111114");
    private static final Color BG_CARD = Color.valueOf("18181b");
    private static final Color BG_ELEVATED_HOVER = Color.valueOf("202025");
    private static final Color BG_INPUT = Color.valueOf("0c0d11");

    // Hairline borders
    private static final Color BORDER_HAIRLINE = new Color(1f, 1f, 1f, 0.08f);
    private static final Color BORDER_STRONG = new Color(1f, 1f, 1f, 0.15f);

    // Text hierarchy
    private static final Color TEXT_PRIMARY = Color.valueOf("f4f4f5");
    private static final Color TEXT_SECONDARY = Color.valueOf("a1a1aa");
    private static final Color TEXT_MUTED = Color.valueOf("71717a");

    // Emerald accent & semantic states
    private static final Color ACCENT_OK = Color.valueOf("10b981");
    private static final Color BG_OK_SOFT = new Color(16f / 255f, 185f / 255f, 129f / 255f, 0.13f);
    private static final Color BG_OK_SOFT_HOVER = new Color(16f / 255f, 185f / 255f, 129f / 255f, 0.22f);
    private static final Color BORDER_OK = new Color(16f / 255f, 185f / 255f, 129f / 255f, 0.38f);
    private static final Color ACCENT_FOCUS = Color.valueOf("34d399");
    private static final Color ACCENT_FOCUS_SOFT = Color.valueOf("6ee7b7");
    private static final Color ACCENT_ERR = Color.valueOf("ef4444");
    private static final Color BG_ERR_SOFT = new Color(239f / 255f, 68f / 255f, 68f / 255f, 0.13f);
    private static final Color BORDER_ERR = new Color(239f / 255f, 68f / 255f, 68f / 255f, 0.38f);
    private static final Color ACCENT_WARN = Color.valueOf("f59e0b");
    private static final Color BG_STAGE_DIM = new Color(0.02f, 0.02f, 0.03f, 0.84f);

    private enum Tab{ MODS, BROWSE, DEV, JOURNAL }
    private enum ModFilter{ ALL, LIVE, OFF, CLIENT_SAFE, CONTENT, FAULTED }

    private final HotwireEngine engine;

    // Custom matte zinc & emerald component styles (no yellow Mindustry defaults)
    private final TextButtonStyle btnDefaultStyle;
    private final TextButtonStyle btnPrimaryStyle;
    private final TextButtonStyle btnTabStyle;
    private final ImageButtonStyle imgBtnStyle;
    private final ImageButtonStyle imgBtnActiveStyle;
    private final ImageButtonStyle imgBtnDangerStyle;
    private final TextFieldStyle fieldStyle;
    private final CheckBoxStyle checkStyle;
    private final ScrollPaneStyle paneStyle;

    private Tab currentTab = Tab.MODS;
    private ModFilter modFilter = ModFilter.ALL;
    private String modSearch = "";
    private boolean batchQueueMode = false;

    private String browseSearch = "";
    private boolean browseSortStars = true;
    private String directRepoInput = "";
    private String browseStatus;
    private Seq<ModListing> cachedCatalog;
    private boolean catalogLoading;

    private String inspectedModName;
    private String lastBanner;
    private Seq<ModConflictDetector.Conflict> activeConflicts = new Seq<>();
    private final ObjectMap<String, Drawable> iconCache = new ObjectMap<>();
    private int journalLevelFilter; // 0=ALL, 1=WARN+, 2=ERROR
    private TextField activeSearchField;

    // Persistent UI references to preserve TextField focus and ScrollPane offset
    private Label headerStatsLabel;
    private Label bannerLabel;
    private Label browseStatusLabel;
    private Table queueStripHolder;
    private Table modsListTable;
    private ScrollPane modsScrollPane;
    private Table browseListTable;
    private ScrollPane browseScrollPane;
    private final ObjectMap<ModFilter, TextButton> filterButtons = new ObjectMap<>();

    public HotwireDialog(HotwireEngine engine){
        super(HotwireI18n.tr("hotwire.title", "Live Mod Manager"), createDialogStyle());
        this.engine = engine;
        this.browseStatus = HotwireI18n.tr("hotwire.browse.status_idle", "[#a1a1aa]Reload index or search catalog[]");
        this.lastBanner = "[#10b981]Ready[] [#a1a1aa]— toggle, install, or hot-reload mods live. Press [#34d399]" + HotwireI18n.escapeMarkup(HotkeyConfig.formatBinding()) + "[] anytime[]";

        this.btnDefaultStyle = createButtonStyle(BG_CARD, BORDER_HAIRLINE, BG_ELEVATED_HOVER, BORDER_STRONG, BG_SURFACE, BORDER_OK, TEXT_PRIMARY, TEXT_PRIMARY);
        this.btnPrimaryStyle = createButtonStyle(BG_OK_SOFT, BORDER_OK, BG_OK_SOFT_HOVER, ACCENT_OK, BG_SURFACE, ACCENT_FOCUS, ACCENT_FOCUS_SOFT, TEXT_PRIMARY);
        this.btnTabStyle = createTabButtonStyle();
        this.imgBtnStyle = createImageButtonStyle(BG_CARD, BORDER_HAIRLINE, BG_ELEVATED_HOVER, BORDER_STRONG, BG_SURFACE, BORDER_OK, TEXT_SECONDARY, TEXT_PRIMARY, ACCENT_OK);
        this.imgBtnActiveStyle = createImageButtonStyle(BG_OK_SOFT, BORDER_OK, BG_OK_SOFT_HOVER, ACCENT_OK, BG_SURFACE, ACCENT_FOCUS, ACCENT_OK, ACCENT_FOCUS_SOFT, ACCENT_FOCUS_SOFT);
        this.imgBtnDangerStyle = createImageButtonStyle(BG_CARD, BORDER_HAIRLINE, BG_ERR_SOFT, BORDER_ERR, BG_SURFACE, ACCENT_ERR, TEXT_SECONDARY, ACCENT_ERR, ACCENT_ERR);
        this.fieldStyle = createFieldStyle();
        this.checkStyle = createCheckStyle();
        this.paneStyle = createScrollPaneStyle();

        // Style BaseDialog header & bottom bar in Matte Black & Emerald
        titleTable.setBackground(solidRect(BG_SURFACE, 0f, 0f));
        titleTable.margin(8f, 12f, 4f, 12f);
        title.setColor(TEXT_PRIMARY);
        if(titleImage != null){
            titleImage.setColor(BORDER_HAIRLINE);
            Cell<?> imgCell = titleTable.getCell(titleImage);
            if(imgCell != null){
                imgCell.height(1f).pad(4f, 0f, 0f, 0f);
            }
        }

        addCloseListener();
        buttons.margin(8f);
        buttons.defaults().height(48f);
        iconTextButton(buttons, HotwireI18n.tr("hotwire.journal.report_bug", "Report Bug"), Icon.warning, btnDefaultStyle, ACCENT_WARN, 18f, this::showReportBugDialog).minWidth(176f).height(48f);
        iconTextButton(buttons, "@back", Icon.left, btnDefaultStyle, TEXT_SECONDARY, 20f, this::hide).minWidth(164f).height(48f);
        iconTextButton(buttons, HotwireI18n.tr("hotwire.btn.install", "Install JAR/ZIP"), Icon.add, btnPrimaryStyle, ACCENT_FOCUS_SOFT, 20f, this::promptInstallLocal).minWidth(200f).height(48f);
        iconTextButton(buttons, HotwireI18n.tr("hotwire.btn.refresh", "Refresh"), Icon.refresh, btnDefaultStyle, TEXT_SECONDARY, 20f, this::rebuild).minWidth(144f).height(48f);

        shown(() -> {
            if(currentTab == Tab.BROWSE && cachedCatalog == null){
                fetchCatalog();
            }
            rebuild();
        });
        onResize(() -> {
            if(isShown()) rebuild();
        });
        // Ctrl+F focuses the active search input (#55)
        keyDown(arc.input.KeyCode.f, () -> {
            if(Core.input != null && Core.input.ctrl() && activeSearchField != null && Core.scene != null){
                Core.scene.setKeyboardFocus(activeSearchField);
            }
        });
    }

    private static DialogStyle createDialogStyle(){
        DialogStyle s = new DialogStyle();
        s.stageBackground = solidRect(BG_STAGE_DIM, 0f, 0f);
        s.background = solidRect(BG_WINDOW, 0f, 0f);
        s.titleFont = Fonts.def;
        s.titleFontColor = TEXT_PRIMARY;
        return s;
    }

    private static TextButtonStyle createButtonStyle(
        Color upFill, Color upBorder,
        Color overFill, Color overBorder,
        Color downFill, Color downBorder,
        Color fontColor, Color overFontColor
    ){
        TextButtonStyle s = new TextButtonStyle();
        s.up = borderedRect(upFill, upBorder, 1f, 12f, 8f);
        s.over = borderedRect(overFill, overBorder, 1f, 12f, 8f);
        s.down = borderedRect(downFill, downBorder, 1f, 12f, 8f);
        s.disabled = borderedRect(BG_SURFACE, BORDER_HAIRLINE, 1f, 12f, 8f);
        s.font = Fonts.def;
        s.fontColor = fontColor;
        s.overFontColor = overFontColor;
        s.downFontColor = TEXT_PRIMARY;
        s.disabledFontColor = TEXT_MUTED;
        return s;
    }

    private static TextButtonStyle createTabButtonStyle(){
        TextButtonStyle s = new TextButtonStyle();
        s.up = borderedRect(BG_CARD, BORDER_HAIRLINE, 1f, 12f, 4f);
        s.over = borderedRect(BG_ELEVATED_HOVER, BORDER_STRONG, 1f, 12f, 4f);
        s.down = borderedRect(BG_OK_SOFT, BORDER_OK, 1f, 12f, 4f);
        s.checked = borderedRect(BG_OK_SOFT, BORDER_OK, 1f, 12f, 4f);
        s.checkedOver = borderedRect(BG_OK_SOFT_HOVER, ACCENT_OK, 1f, 12f, 4f);
        s.disabled = borderedRect(BG_SURFACE, BORDER_HAIRLINE, 1f, 12f, 4f);
        s.font = Fonts.def;
        s.fontColor = TEXT_SECONDARY;
        s.overFontColor = TEXT_PRIMARY;
        s.downFontColor = ACCENT_FOCUS_SOFT;
        s.checkedFontColor = ACCENT_OK;
        s.checkedOverFontColor = ACCENT_FOCUS_SOFT;
        s.disabledFontColor = TEXT_MUTED;
        return s;
    }

    private static ImageButtonStyle createImageButtonStyle(
        Color upFill, Color upBorder,
        Color overFill, Color overBorder,
        Color downFill, Color downBorder,
        Color imgUp, Color imgOver, Color imgDown
    ){
        ImageButtonStyle s = new ImageButtonStyle();
        s.up = borderedRect(upFill, upBorder, 1f, 8f, 8f);
        s.over = borderedRect(overFill, overBorder, 1f, 8f, 8f);
        s.down = borderedRect(downFill, downBorder, 1f, 8f, 8f);
        s.disabled = borderedRect(BG_SURFACE, BORDER_HAIRLINE, 1f, 8f, 8f);
        s.imageUpColor = imgUp;
        s.imageOverColor = imgOver;
        s.imageDownColor = imgDown;
        s.imageDisabledColor = TEXT_MUTED;
        return s;
    }

    private static TextFieldStyle createFieldStyle(){
        TextFieldStyle s = new TextFieldStyle();
        s.font = Fonts.def;
        s.fontColor = TEXT_PRIMARY;
        s.focusedFontColor = TEXT_PRIMARY;
        s.disabledFontColor = TEXT_MUTED;
        s.messageFont = Fonts.def;
        s.messageFontColor = TEXT_MUTED;
        s.background = borderedRect(BG_INPUT, BORDER_HAIRLINE, 1f, 12f, 8f);
        s.focusedBackground = borderedRect(BG_INPUT, ACCENT_FOCUS, 1f, 12f, 8f);
        s.disabledBackground = borderedRect(BG_SURFACE, BORDER_HAIRLINE, 1f, 12f, 8f);
        s.invalidBackground = borderedRect(BG_INPUT, ACCENT_ERR, 1f, 12f, 8f);
        s.cursor = solidRect(ACCENT_FOCUS, 2f, 0f);
        s.selection = solidRect(BG_OK_SOFT_HOVER, 0f, 0f);
        return s;
    }

    private static CheckBoxStyle createCheckStyle(){
        CheckBoxStyle s = new CheckBoxStyle();
        s.font = Fonts.def;
        s.fontColor = TEXT_SECONDARY;
        s.overFontColor = TEXT_PRIMARY;
        s.checkedFontColor = TEXT_PRIMARY;
        s.checkedOverFontColor = TEXT_PRIMARY;
        s.disabledFontColor = TEXT_MUTED;
        s.checkboxOff = checkboxDrawable(BG_INPUT, BORDER_STRONG, null);
        s.checkboxOver = checkboxDrawable(BG_ELEVATED_HOVER, BORDER_STRONG, null);
        s.checkboxOn = checkboxDrawable(BG_OK_SOFT, BORDER_OK, ACCENT_OK);
        s.checkboxOnOver = checkboxDrawable(BG_OK_SOFT_HOVER, ACCENT_FOCUS, ACCENT_FOCUS);
        s.checkboxOffDisabled = checkboxDrawable(BG_SURFACE, BORDER_HAIRLINE, null);
        s.checkboxOnDisabled = checkboxDrawable(BG_SURFACE, BORDER_HAIRLINE, TEXT_MUTED);
        return s;
    }

    private static ScrollPaneStyle createScrollPaneStyle(){
        ScrollPaneStyle s = new ScrollPaneStyle();
        s.vScroll = solidRect(BG_SURFACE, 8f, 0f);
        s.vScrollKnob = borderedRect(BG_CARD, BORDER_STRONG, 1f, 0f, 0f);
        s.vScrollKnob.setMinHeight(24f);
        s.hScroll = solidRect(BG_SURFACE, 0f, 8f);
        s.hScrollKnob = borderedRect(BG_CARD, BORDER_STRONG, 1f, 0f, 0f);
        s.hScrollKnob.setMinWidth(24f);
        return s;
    }

    private static Drawable solidRect(Color fill, float minWidth, float minHeight){
        BaseDrawable d = new BaseDrawable(){
            @Override
            public void draw(float x, float y, float width, float height){
                if(Tex.whiteui == null || fill == null || fill.a <= 0f) return;
                Color prev = Draw.getColor();
                float pr = prev.r, pg = prev.g, pb = prev.b, pa = prev.a;
                Draw.color(fill.r, fill.g, fill.b, fill.a * pa);
                Tex.whiteui.draw(x, y, width, height);
                Draw.color(pr, pg, pb, pa);
            }

            @Override
            public void draw(float x, float y, float originX, float originY, float width, float height, float scaleX, float scaleY, float rotation){
                draw(x, y, width * scaleX, height * scaleY);
            }
        };
        d.setMinWidth(minWidth);
        d.setMinHeight(minHeight);
        return d;
    }

    private static Drawable borderedRect(Color fill, Color border, float borderPx, float padH, float padV){
        BaseDrawable d = new BaseDrawable(){
            @Override
            public void draw(float x, float y, float width, float height){
                if(Tex.whiteui == null) return;
                Color prev = Draw.getColor();
                float pr = prev.r, pg = prev.g, pb = prev.b, pa = prev.a;

                if(fill != null && fill.a > 0f){
                    Draw.color(fill.r, fill.g, fill.b, fill.a * pa);
                    Tex.whiteui.draw(x, y, width, height);
                }
                if(border != null && border.a > 0f && borderPx > 0f && width >= borderPx * 2f && height >= borderPx * 2f){
                    Draw.color(border.r, border.g, border.b, border.a * pa);
                    Tex.whiteui.draw(x, y, width, borderPx);
                    Tex.whiteui.draw(x, y + height - borderPx, width, borderPx);
                    float innerH = height - borderPx * 2f;
                    if(innerH > 0f){
                        Tex.whiteui.draw(x, y + borderPx, borderPx, innerH);
                        Tex.whiteui.draw(x + width - borderPx, y + borderPx, borderPx, innerH);
                    }
                }
                Draw.color(pr, pg, pb, pa);
            }

            @Override
            public void draw(float x, float y, float originX, float originY, float width, float height, float scaleX, float scaleY, float rotation){
                draw(x, y, width * scaleX, height * scaleY);
            }
        };
        d.setLeftWidth(padH);
        d.setRightWidth(padH);
        d.setTopHeight(padV);
        d.setBottomHeight(padV);
        return d;
    }

    private static Drawable checkboxDrawable(Color fill, Color border, Color indicator){
        BaseDrawable d = new BaseDrawable(){
            @Override
            public void draw(float x, float y, float width, float height){
                if(Tex.whiteui == null) return;
                Color prev = Draw.getColor();
                float pr = prev.r, pg = prev.g, pb = prev.b, pa = prev.a;

                Draw.color(fill.r, fill.g, fill.b, fill.a * pa);
                Tex.whiteui.draw(x, y, width, height);

                Draw.color(border.r, border.g, border.b, border.a * pa);
                Tex.whiteui.draw(x, y, width, 1f);
                Tex.whiteui.draw(x, y + height - 1f, width, 1f);
                if(height > 2f){
                    Tex.whiteui.draw(x, y + 1f, 1f, height - 2f);
                    Tex.whiteui.draw(x + width - 1f, y + 1f, 1f, height - 2f);
                }

                if(indicator != null && width >= 10f && height >= 10f){
                    float inset = Math.max(4f, width * 0.25f);
                    Draw.color(indicator.r, indicator.g, indicator.b, indicator.a * pa);
                    Tex.whiteui.draw(x + inset, y + inset, width - inset * 2f, height - inset * 2f);
                }
                Draw.color(pr, pg, pb, pa);
            }

            @Override
            public void draw(float x, float y, float originX, float originY, float width, float height, float scaleX, float scaleY, float rotation){
                draw(x, y, width * scaleX, height * scaleY);
            }
        };
        d.setMinWidth(20f);
        d.setMinHeight(20f);
        return d;
    }

    private Cell<TextButton> iconTextButton(Table parent, String text, Drawable icon, TextButtonStyle style, Color iconColor, float iconSize, Runnable onClick){
        Cell<TextButton> cell = parent.button(text, icon, style, iconSize, onClick);
        TextButton btn = cell.get();
        if(btn.getLabel() != null){
            btn.getLabel().setWrap(false);
        }
        if(btn.getCells().size >= 2){
            Cell<?> imgCell = btn.getCells().get(0);
            imgCell.padRight(8f);
            if(imgCell.get() instanceof Image img){
                img.setColor(iconColor);
            }
            Cell<?> lblCell = btn.getCells().get(1);
            lblCell.padRight(4f);
        }
        return cell;
    }

    private static String clampText(String s, int max){
        if(s == null) return "";
        String clean = Strings.stripColors(s).replace('\n', ' ').trim();
        return clean.length() > max ? clean.substring(0, max - 3) + "..." : clean;
    }

    private void promptInstallLocal(){
        FileChooser.open("zip", "jar")
            .title(HotwireI18n.tr("hotwire.chooser.install", "Live Mod Manager — Install Mod"))
            .submit(file -> {
                HotOperationResult res = engine.hotInstall(file);
                updateBanner(res);
                refreshActiveView();
            });
    }

    private void promptWatchExternal(){
        FileChooser.open("jar", "zip")
            .title(HotwireI18n.tr("hotwire.chooser.watch_jar", "Live Mod Manager — Watch External JAR"))
            .submit(file -> {
                String label = "ext:" + file.nameWithoutExtension();
                engine.devWatcher().watchExternalBuild(label, file);
                setBannerText(HotwireI18n.trf("hotwire.banner.watching", "[#10b981]Watching[] [#f4f4f5]{0}[]", file.absolutePath()));
                rebuild();
            });
    }

    private void setBannerText(String text){
        this.lastBanner = text;
        if(bannerLabel != null){
            bannerLabel.setText(text);
        }
    }

    private void updateBanner(HotOperationResult res){
        if(res == null) return;
        if(res.success){
            String color = res.worldReloadRecommended ? "#f59e0b" : "#10b981";
            setBannerText("[" + color + "]" + HotwireI18n.escapeMarkup(res.summary()) + "[]");
        }else{
            setBannerText("[#ef4444]" + HotwireI18n.escapeMarkup(res.summary()) + "[]");
        }
    }

    private void setBrowseStatus(String text){
        this.browseStatus = text;
        if(browseStatusLabel != null){
            browseStatusLabel.setText(text);
        }
    }

    public void refreshFromNotification(){
        refreshActiveView();
    }

    private void refreshActiveView(){
        refreshHeaderStats();
        refreshQueueStrip();
        if(currentTab == Tab.MODS && modsListTable != null){
            refreshConflicts();
            rebuildModsList();
        }else if(currentTab == Tab.BROWSE && browseListTable != null){
            rebuildBrowseList();
        }else{
            rebuild();
        }
    }

    private void refreshConflicts(){
        if(Vars.mods == null) return;
        activeConflicts = ModConflictDetector.detect(Vars.mods.getMods(), true);
    }

    private void refreshHeaderStats(){
        if(headerStatsLabel == null) return;
        Seq<LoadedMod> all = Vars.mods.getMods();
        int liveCount = all.count(LoadedMod::enabled);
        int clCount = engine.classLoaderRegistry().childCount();
        boolean isMpClient = Vars.net != null && Vars.net.client();

        String ver = "1.0.1";
        if(Vars.mods != null){
            LoadedMod self = Vars.mods.getMod(HotwireEngine.SELF_MOD_NAME);
            if(self != null && self.meta != null && self.meta.version != null && !self.meta.version.isEmpty()){
                ver = self.meta.version;
            }
        }
        headerStatsLabel.setText("[#10b981]" + HotwireI18n.tr("hotwire.title", "Live Mod Manager") + "[]  [#71717a]v" + ver + "[]  "
            + "[#a1a1aa]" + HotwireI18n.tr("hotwire.header.live", "Live") + " [#f4f4f5]" + liveCount + "/" + all.size + "[]  "
            + "[#a1a1aa]" + HotwireI18n.tr("hotwire.header.cl", "CL") + " [#f4f4f5]" + clCount + "[]"
            + (engine.devWatcher().isEnabled() ? "  [#34d399]" + HotwireI18n.tr("hotwire.header.dev", "Dev") + "[]" : "")
            + (isMpClient ? "  [#f59e0b]" + HotwireI18n.tr("hotwire.header.mp_safe", "MP Safe") + "[]" : ""));
    }

    private void fetchCatalog(){
        if(catalogLoading) return;
        if(Vars.ui == null || Vars.ui.mods == null || Vars.ui.mods.browser == null){
            setBrowseStatus(HotwireI18n.tr("hotwire.browse.unavailable", "[#ef4444]Catalog browser unavailable[]"));
            return;
        }
        catalogLoading = true;
        setBrowseStatus(HotwireI18n.tr("hotwire.browse.fetching", "[#34d399]Fetching catalog...[]"));
        Vars.ui.mods.browser.getModList(list -> Core.app.post(() -> {
            catalogLoading = false;
            cachedCatalog = list == null ? new Seq<>() : list.copy();
            setBrowseStatus(HotwireI18n.trf("hotwire.browse.loaded", "[#10b981]Loaded {0} mods[] [#a1a1aa]— select Hot-Install to load live[]", cachedCatalog.size));
            if(isShown() && currentTab == Tab.BROWSE){
                if(browseListTable != null){
                    rebuildBrowseList();
                }else{
                    rebuild();
                }
            }
        }));
    }

    public void rebuild(){
        cont.clear();
        cont.marginBottom(64f);
        cont.defaults().growX();
        modsListTable = null;
        modsScrollPane = null;
        browseListTable = null;
        browseScrollPane = null;
        browseStatusLabel = null;
        activeSearchField = null;
        filterButtons.clear();

        float availW = Math.max(544f, Core.graphics.getWidth() / Scl.scl() - 64f);
        float width = Math.min(availW, 976f);

        cont.table(solidRect(BG_WINDOW, 0f, 0f), root -> {
            root.top().left().margin(12f);
            root.defaults().growX();

            // 1. Header & Tabs
            buildHeader(root);

            // 2. Dynamic Queue / Undo strip holder
            queueStripHolder = root.table().growX().get();
            root.row();
            refreshQueueStrip();

            // 3. Active tab body
            switch(currentTab){
                case MODS -> buildModsTab(root);
                case BROWSE -> buildBrowseTab(root);
                case DEV -> buildDevTab(root);
                case JOURNAL -> buildJournalTab(root);
            }
        }).width(width).growY();
    }

    private void buildHeader(Table root){
        root.table(borderedRect(BG_SURFACE, BORDER_HAIRLINE, 1f, 0f, 0f), hdr -> {
            hdr.left().margin(12f);

            hdr.table(top -> {
                top.left();
                headerStatsLabel = top.add("").left().minWidth(0f).growX().get();
                refreshHeaderStats();

                top.table(tabs -> {
                    tabs.right().defaults().height(32f).padLeft(4f);
                    addTabButton(tabs, HotwireI18n.tr("hotwire.tab.mods", "Mods"), Tab.MODS, 80f);
                    addTabButton(tabs, HotwireI18n.tr("hotwire.tab.browse", "Browse"), Tab.BROWSE, 92f);
                    addTabButton(tabs, HotwireI18n.tr("hotwire.tab.dev", "Dev Mode"), Tab.DEV, 100f);
                    addTabButton(tabs, HotwireI18n.tr("hotwire.tab.journal", "Journal"), Tab.JOURNAL, 92f);
                }).right();
            }).growX().row();

            hdr.table(borderedRect(BG_WINDOW, BORDER_HAIRLINE, 1f, 0f, 0f), bar -> {
                bar.left().margin(8f);
                bannerLabel = bar.add(lastBanner).left().wrap().minWidth(0f).growX().get();
            }).growX().padTop(8f);
        }).growX().padBottom(8f).row();
    }

    private void addTabButton(Table tabs, String label, Tab tab, float w){
        boolean active = (currentTab == tab);
        tabs.button(label, btnTabStyle, () -> {
            if(currentTab == tab) return;
            currentTab = tab;
            if(tab == Tab.BROWSE && cachedCatalog == null){
                fetchCatalog();
            }
            rebuild();
        }).minWidth(w).checked(active);
    }

    private void refreshQueueStrip(){
        if(queueStripHolder == null) return;
        queueStripHolder.clear();

        boolean hasQueue = !engine.pendingQueue().isEmpty();
        boolean hasUndo = engine.canUndo();
        if(!hasQueue && !hasUndo) return;

        queueStripHolder.table(borderedRect(BG_CARD, BORDER_HAIRLINE, 1f, 0f, 0f), strip -> {
            strip.left().margin(8f);
            if(hasQueue){
                StringBuilder q = new StringBuilder(HotwireI18n.trf("hotwire.queue.pending", "[#f59e0b]Pending ({0})[]", engine.pendingQueue().size)).append(" ");
                for(int i = 0; i < engine.pendingQueue().size; i++){
                    if(i > 0) q.append(", ");
                    q.append(engine.pendingQueue().get(i).toString());
                }
                strip.add(q.toString()).left().wrap().minWidth(0f).growX();
                iconTextButton(strip, HotwireI18n.tr("hotwire.queue.apply_all", "Apply All"), Icon.play, btnPrimaryStyle, ACCENT_FOCUS_SOFT, 16f, () -> {
                    Seq<HotOperationResult> results = engine.applyPendingQueue();
                    if(!results.isEmpty()) updateBanner(results.peek());
                    refreshActiveView();
                }).height(36f).minWidth(128f).padLeft(8f);
                iconTextButton(strip, HotwireI18n.tr("hotwire.queue.clear", "Clear"), Icon.cancel, btnDefaultStyle, TEXT_SECONDARY, 16f, () -> {
                    engine.clearPendingQueue();
                    refreshQueueStrip();
                }).height(36f).minWidth(96f).padLeft(8f);
            }else{
                strip.add(HotwireI18n.tr("hotwire.queue.undo_available", "[#71717a]Undo available for last live toggle[]")).left().minWidth(0f).growX();
            }

            if(hasUndo){
                UndoEntry u = engine.peekUndo();
                String undoLabel = u.wasEnabledBefore
                    ? HotwireI18n.trf("hotwire.queue.undo_enable", "Undo: Enable {0}", u.modName)
                    : HotwireI18n.trf("hotwire.queue.undo_disable", "Undo: Disable {0}", u.modName);
                iconTextButton(strip, clampText(undoLabel, 32), Icon.undo, btnDefaultStyle, TEXT_SECONDARY, 16f, () -> {
                    HotOperationResult res = engine.undoLast();
                    updateBanner(res);
                    refreshActiveView();
                }).height(36f).padLeft(8f).minWidth(176f);
            }
        }).growX().padBottom(8f);
    }

    private void buildModsTab(Table root){
        // Toolbar (built once per tab switch — TextField keeps keyboard focus while typing and filtering)
        root.table(borderedRect(BG_SURFACE, BORDER_HAIRLINE, 1f, 0f, 0f), tools -> {
            tools.left().margin(12f);

            tools.table(searchRow -> {
                searchRow.left();
                searchRow.image(Icon.zoom).color(TEXT_MUTED).size(20f).padRight(8f);
                TextField searchField = searchRow.field(modSearch, fieldStyle, text -> {
                    modSearch = text;
                    rebuildModsList();
                }).height(36f).minWidth(0f).growX().get();
                activeSearchField = searchField;
                searchField.setMessageText(HotwireI18n.tr("hotwire.mods.search", "Search installed mods"));

                CheckBox batchCheck = new CheckBox(HotwireI18n.tr("hotwire.mods.batch_queue", "Batch Queue"), checkStyle);
                batchCheck.getImageCell().size(20f).padRight(6f);
                batchCheck.setChecked(batchQueueMode);
                batchCheck.changed(() -> {
                    batchQueueMode = batchCheck.isChecked();
                    setBannerText(batchQueueMode
                        ? HotwireI18n.tr("hotwire.banner.batch_on", "[#f59e0b]Batch Queue active[] [#a1a1aa]— changes wait for Apply All[]")
                        : HotwireI18n.tr("hotwire.banner.batch_off", "[#10b981]Instant Live active[] [#a1a1aa]— changes apply immediately[]"));
                });
                searchRow.add(batchCheck).padLeft(12f);
            }).growX().padBottom(2f).row();

            tools.table(filters -> {
                filters.left().defaults().height(32f).padRight(4f).padTop(8f);
                addFilterChip(filters, HotwireI18n.tr("hotwire.filter.all", "All"), ModFilter.ALL);
                addFilterChip(filters, HotwireI18n.tr("hotwire.filter.live", "Live"), ModFilter.LIVE);
                addFilterChip(filters, HotwireI18n.tr("hotwire.filter.off", "Off"), ModFilter.OFF);
                addFilterChip(filters, HotwireI18n.tr("hotwire.filter.client_safe", "Client-Safe"), ModFilter.CLIENT_SAFE);
                addFilterChip(filters, HotwireI18n.tr("hotwire.filter.content", "Content"), ModFilter.CONTENT);
                addFilterChip(filters, HotwireI18n.tr("hotwire.filter.faulted", "Faulted"), ModFilter.FAULTED);
            }).left().growX().row();

            // Profiles & bulk actions strip with visible horizontal scroll arrows
            scrollableRowWithArrows(tools, profRow -> {
                profRow.left().defaults().height(30f).padRight(6f);
                profRow.add("[#71717a]" + HotwireI18n.tr("hotwire.profiles.label", "Profiles:") + "[]").padLeft(4f).padRight(6f);
                Seq<ModProfiles.Profile> profiles = ModProfiles.allProfiles();
                for(int i = 0; i < profiles.size; i++){
                    ModProfiles.Profile p = profiles.get(i);
                    String pLabel = p.builtin ? switch(p.name){
                        case ModProfiles.PRESET_VANILLA -> HotwireI18n.tr("hotwire.profiles.vanilla", "Vanilla");
                        case ModProfiles.PRESET_MP_SAFE -> HotwireI18n.tr("hotwire.profiles.mp_safe", "MP-Safe");
                        default -> HotwireI18n.tr("hotwire.profiles.all", "All");
                    } : p.name;
                    profRow.button(pLabel, btnDefaultStyle, () -> {
                        Seq<HotOperationResult> res = ModProfiles.applyProfile(engine, p);
                        if(!res.isEmpty()) updateBanner(res.peek());
                        else setBannerText(HotwireI18n.trf("hotwire.profiles.applied", "[#10b981]Profile ''{0}'' applied[]", pLabel));
                        refreshActiveView();
                    }).pad(0f, 10f, 0f, 10f);
                    if(!p.builtin){
                        profRow.button(Icon.trash, imgBtnDangerStyle, 14f, () -> {
                            ModProfiles.deleteCustomProfile(p.name);
                            rebuild();
                        }).size(28f).tooltip(HotwireI18n.tr("hotwire.tip.delete", "Delete"));
                    }
                }
                profRow.button("+ " + HotwireI18n.tr("hotwire.profiles.save", "Save"), btnPrimaryStyle, this::promptSaveProfile)
                    .pad(0f, 10f, 0f, 10f);
                profRow.button(HotwireI18n.tr("hotwire.bulk.disable_content", "Disable Content"), btnDefaultStyle, () -> {
                    Seq<LoadedMod> snapshot = Vars.mods.getMods().copy();
                    HotOperationResult last = null;
                    for(int i = 0; i < snapshot.size; i++){
                        LoadedMod m = snapshot.get(i);
                        if(m != null && m.enabled() && !HotwireEngine.SELF_MOD_NAME.equals(m.name) && !engine.isClientOnlySafe(m)){
                            last = engine.hotDisable(m.name);
                        }
                    }
                    if(last != null) updateBanner(last);
                    refreshActiveView();
                }).pad(0f, 10f, 0f, 10f);
                profRow.button(HotwireI18n.tr("hotwire.bulk.check_leaks", "Check CL Leaks"), btnDefaultStyle, () -> {
                    Seq<String> leaked = engine.classLoaderRegistry().findLeakedLoaders();
                    setBannerText(leaked.isEmpty()
                        ? HotwireI18n.tr("hotwire.bulk.no_leaks", "[#10b981]No leaked ClassLoaders after GC[]")
                        : HotwireI18n.trf("hotwire.bulk.leaks_found", "[#f59e0b]Retained unloaded ClassLoader(s): {0}[]", leaked.toString(", ")));
                    refreshHeaderStats();
                }).pad(0f, 10f, 0f, 10f);
                if(engine.crashGuard().quarantinedCount() > 0){
                    profRow.button(HotwireI18n.tr("hotwire.bulk.clear_quarantine", "Clear Quarantine"), btnDefaultStyle, () -> {
                        int cleared = engine.clearAllFaults();
                        setBannerText(HotwireI18n.trf("hotwire.bulk.cleared_quarantine", "[#10b981]Cleared {0} quarantined mod(s)[]", cleared));
                        refreshActiveView();
                    }).pad(0f, 10f, 0f, 10f);
                }
            }, 36f).padTop(8f);
        }).growX().padBottom(8f).row();

        // Scrollable list container (rebuilt in-place without losing search focus or scroll offset)
        refreshConflicts();
        modsListTable = new Table();
        modsListTable.top().left();
        modsScrollPane = root.pane(paneStyle, modsListTable).grow().scrollX(false).get();
        modsScrollPane.setFadeScrollBars(false);
        root.row();

        rebuildModsList();
    }

    private void addFilterChip(Table row, String label, ModFilter filter){
        boolean active = (modFilter == filter);
        TextButton btn = row.button(label, btnTabStyle, () -> {
            if(modFilter == filter) return;
            modFilter = filter;
            for(ObjectMap.Entry<ModFilter, TextButton> entry : filterButtons){
                entry.value.setChecked(entry.key == modFilter);
            }
            rebuildModsList();
        }).pad(0f, 12f, 0f, 12f).checked(active).get();
        filterButtons.put(filter, btn);
    }

    private void promptSaveProfile(){
        if(Vars.ui == null) return;
        Vars.ui.showTextInput(
            HotwireI18n.tr("hotwire.profiles.save_title", "Save Mod Profile"),
            HotwireI18n.tr("hotwire.profiles.save_prompt", "Profile name:"),
            "",
            name -> {
                if(name == null || name.trim().isEmpty()) return;
                ModProfiles.saveCurrentProfile(name.trim(), Vars.mods.getMods());
                setBannerText(HotwireI18n.trf("hotwire.profiles.saved", "[#10b981]Saved profile ''{0}''[]", name.trim()));
                rebuild();
            }
        );
    }

    private void rebuildModsList(){
        if(modsListTable == null) return;
        float savedScrollY = modsScrollPane != null ? modsScrollPane.getScrollY() : 0f;

        modsListTable.clear();
        modsListTable.top().left().defaults().growX().padBottom(8f);

        Seq<LoadedMod> allMods = Vars.mods.getMods();
        // Prune iconCache entries for removed mods so disposed textures aren't retained
        if(!iconCache.isEmpty()){
            ObjectSet<String> liveNames = new ObjectSet<>();
            for(int i = 0; i < allMods.size; i++){
                LoadedMod m = allMods.get(i);
                if(m != null && m.name != null) liveNames.add(m.name);
            }
            Seq<String> staleIcons = null;
            for(String key : iconCache.keys()){
                if(!liveNames.contains(key)){
                    if(staleIcons == null) staleIcons = new Seq<>();
                    staleIcons.add(key);
                }
            }
            if(staleIcons != null){
                for(int i = 0; i < staleIcons.size; i++) iconCache.remove(staleIcons.get(i));
            }
        }
        if(!activeConflicts.isEmpty()){
            modsListTable.table(borderedRect(BG_CARD, BORDER_ERR, 1f, 0f, 0f), warn -> {
                warn.left().margin(8f);
                warn.add("[#f59e0b]" + HotwireI18n.trf("hotwire.conflicts.banner",
                    "{0} active mod conflict(s) detected — open Journal for details", activeConflicts.size) + "[]")
                    .left().wrap().minWidth(0f).growX();
                TextButton jBtn = warn.button(HotwireI18n.tr("hotwire.tab.journal", "Journal"), btnDefaultStyle, () -> {
                    currentTab = Tab.JOURNAL;
                    rebuild();
                }).height(34f).padLeft(8f).minWidth(116f).get();
                if(jBtn.getLabel() != null) jBtn.getLabel().setWrap(false);
            }).growX().row();
        }
        String q = modSearch == null ? "" : modSearch.trim().toLowerCase();
        int shownCount = 0;

        for(int i = 0; i < allMods.size; i++){
            LoadedMod mod = allMods.get(i);
            if(!matchesFilter(mod, q)) continue;
            addModCard(modsListTable, mod);
            shownCount++;
        }

        if(shownCount == 0){
            modsListTable.add("[#71717a]" + HotwireI18n.tr("hotwire.mods.none_match", "No mods match the current filter") + "[]").pad(24f);
        }

        if(modsScrollPane != null){
            modsScrollPane.layout();
            modsScrollPane.setScrollYForce(Math.min(savedScrollY, modsScrollPane.getMaxY()));
        }
    }

    private boolean matchesFilter(LoadedMod mod, String q){
        if(!q.isEmpty()){
            String dn = mod.meta.displayName == null ? "" : Strings.stripColors(mod.meta.displayName).toLowerCase();
            String nm = mod.name == null ? "" : mod.name.toLowerCase();
            String au = mod.meta.author == null ? "" : Strings.stripColors(mod.meta.author).toLowerCase();
            if(!dn.contains(q) && !nm.contains(q) && !au.contains(q)) return false;
        }
        return switch(modFilter){
            case ALL -> true;
            case LIVE -> mod.enabled();
            case OFF -> !mod.enabled();
            case CLIENT_SAFE -> engine.isClientOnlySafe(mod);
            case CONTENT -> !engine.isClientOnlySafe(mod);
            case FAULTED -> engine.crashGuard().isQuarantined(mod.name) || mod.hasContentErrors();
        };
    }

    private void addModCard(Table parent, LoadedMod mod){
        boolean isSelf = HotwireEngine.SELF_MOD_NAME.equals(mod.name);
        boolean active = mod.enabled();
        boolean quarantined = engine.crashGuard().isQuarantined(mod.name);
        boolean watching = engine.devWatcher().isWatching(mod.name);
        boolean clientSafe = engine.isClientOnlySafe(mod);
        RegistrationJournal.ModRecord rec = engine.journal().get(mod.name);

        Color cardBg = active ? BG_CARD : BG_SURFACE;
        Color cardBorder = quarantined ? BORDER_ERR : (active ? BORDER_STRONG : BORDER_HAIRLINE);

        parent.table(borderedRect(cardBg, cardBorder, 1f, 0f, 0f), card -> {
            card.left().margin(12f);

            // Icon (40x40 on 4px grid, cached per mod)
            if(mod.iconTexture != null){
                Drawable cachedIcon = iconCache.get(mod.name);
                if(cachedIcon == null || !(cachedIcon instanceof TextureRegionDrawable trd) || trd.getRegion().texture != mod.iconTexture){
                    cachedIcon = new TextureRegionDrawable(new TextureRegion(mod.iconTexture));
                    iconCache.put(mod.name, cachedIcon);
                }
                card.image(cachedIcon).size(40f).padRight(12f);
            }else{
                card.image(Icon.book).color(active ? ACCENT_OK : TEXT_MUTED).size(32f).pad(4f).padRight(12f);
            }

            // Info column with strict minWidth(0) so it never pushes right buttons off-screen
            card.table(info -> {
                info.left();
                String typeBadge = mod.isJava() ? "[#34d399]" + HotwireI18n.tr("hotwire.badge.java", "Java") + "[]" :
                    (mod.root != null && mod.root.child("scripts").exists()
                        ? "[#f59e0b]" + HotwireI18n.tr("hotwire.badge.js", "JS") + "[]"
                        : "[#a1a1aa]" + HotwireI18n.tr("hotwire.badge.data", "Data") + "[]");
                String scopeBadge = clientSafe
                    ? "[#10b981]" + HotwireI18n.tr("hotwire.badge.client", "Client") + "[]"
                    : "[#a1a1aa]" + HotwireI18n.tr("hotwire.badge.content", "Content") + "[]";
                String statusBadge = isSelf ? "[#10b981]" + HotwireI18n.tr("hotwire.badge.core", "Core") + "[]"
                    : (quarantined ? "[#ef4444]" + HotwireI18n.tr("hotwire.badge.quarantined", "Quarantined") + "[]"
                        : (active ? "[#10b981]" + HotwireI18n.tr("hotwire.badge.live", "Live") + "[]"
                            : "[#71717a]" + HotwireI18n.tr("hotwire.badge.off", "Off") + "[]"));
                String watchBadge = watching ? "  [#34d399]" + HotwireI18n.tr("hotwire.badge.dev", "Dev") + "[]" : "";

                String titleText = clampText(mod.meta.displayName != null ? mod.meta.displayName : mod.name, 42);
                String ver = clampText(mod.meta.version != null ? mod.meta.version : "", 18);
                info.add(typeBadge + " · " + scopeBadge + "  [#f4f4f5]" + titleText + "[]  [#71717a]" + ver + "[]  " + statusBadge + watchBadge)
                    .left().wrap().minWidth(0f).growX().row();

                String author = clampText(mod.meta.author != null ? mod.meta.author : HotwireI18n.tr("hotwire.mods.unknown", "unknown"), 32);
                info.add("[#71717a]" + mod.name + " · " + HotwireI18n.trf("hotwire.mods.by", "by {0}", author) + "[]").left().minWidth(0f).growX().padTop(4f).row();

                if(rec != null && active){
                    info.add("[#a1a1aa]ev=" + rec.events.size
                        + "  ui=" + rec.totalUiCount()
                        + "  tmr=" + rec.timers.size
                        + "  cnt=" + rec.contents.size
                        + "  tech=" + rec.techNodes.size
                        + "  spr=" + rec.sprites.size
                        + "  bnd=" + rec.bundles.size
                        + "  tree=" + rec.treeFiles.size + "[]").left().wrap().minWidth(0f).growX().padTop(4f).row();
                }

                if(quarantined){
                    info.add("[#ef4444]CrashGuard: " + HotwireI18n.escapeMarkup(clampText(engine.crashGuard().getLastFault(mod.name), 120)) + "[]")
                        .left().wrap().minWidth(0f).growX().padTop(4f).row();
                }

                // Package B #24/#25: risk & conflict badges
                if(!isSelf){
                    ModRiskScanner.RiskReport risk = ModRiskScanner.scan(mod);
                    Seq<ModConflictDetector.Conflict> modConflicts = ModConflictDetector.conflictsForMod(activeConflicts, mod.name);
                    if(risk.level != ModRiskScanner.RiskLevel.LOW || !modConflicts.isEmpty()){
                        String riskColor = risk.level == ModRiskScanner.RiskLevel.HIGH ? "#ef4444" : "#f59e0b";
                        StringBuilder line = new StringBuilder();
                        if(risk.level != ModRiskScanner.RiskLevel.LOW){
                            line.append("[").append(riskColor).append("]").append(risk.level.name()).append("[] [#71717a]")
                                .append(clampText(risk.summaryBadges(), 72)).append("[]");
                        }
                        if(!modConflicts.isEmpty()){
                            if(line.length() > 0) line.append("  ");
                            line.append("[#f59e0b]")
                                .append(HotwireI18n.trf("hotwire.conflicts.badge", "Conflict ({0})", modConflicts.size))
                                .append("[]");
                        }
                        info.add(line.toString()).left().wrap().minWidth(0f).growX().padTop(4f).row();
                    }
                }
            }).left().minWidth(0f).growX().padRight(8f);

            // Compact action buttons (36f height, 4px gap)
            card.table(actions -> {
                actions.right().defaults().height(36f).padLeft(4f);
                if(isSelf){
                    String selfLabel = active
                        ? HotwireI18n.tr("hotwire.mods.disable", "Disable")
                        : HotwireI18n.tr("hotwire.mods.enable", "Enable");
                    iconTextButton(actions,
                        selfLabel,
                        active ? Icon.pause : Icon.play,
                        active ? btnDefaultStyle : btnPrimaryStyle,
                        active ? TEXT_SECONDARY : ACCENT_FOCUS_SOFT,
                        16f,
                        () -> {
                            updateBanner(active ? engine.hotDisable(mod.name) : engine.hotEnable(mod.name));
                            refreshActiveView();
                        }).minWidth(148f);
                    ImageButton delSelf = actions.button(Icon.trash, imgBtnStyle, 16f, () -> {
                        if(Vars.ui != null){
                            Vars.ui.showConfirm(
                                "Remove Live Mod Manager",
                                "Remove Live Mod Manager? It will be deleted now (or on exit if locked) and finish unloading after restart.",
                                () -> {
                                    updateBanner(engine.hotRemove(mod.name));
                                    refreshActiveView();
                                }
                            );
                        }
                    }).size(36f).get();
                    if(delSelf.getImageCell() != null) delSelf.getImageCell().size(18f);
                    delSelf.getImage().setScaling(Scaling.fit);
                    return;
                }

                String toggleLabel = active
                    ? HotwireI18n.tr("hotwire.mods.disable", "Disable")
                    : HotwireI18n.tr("hotwire.mods.enable", "Enable");
                iconTextButton(actions,
                    toggleLabel,
                    active ? Icon.pause : Icon.play,
                    active ? btnDefaultStyle : btnPrimaryStyle,
                    active ? TEXT_SECONDARY : ACCENT_FOCUS_SOFT,
                    16f,
                    () -> {
                        if(batchQueueMode){
                            engine.queueTask(active ? PendingAction.DISABLE : PendingAction.ENABLE, mod.name);
                            setBannerText(HotwireI18n.trf("hotwire.banner.queued", "[#f59e0b]Queued {0} for ''{1}''[]", toggleLabel, mod.name));
                            refreshActiveView();
                        }else if(active){
                            Seq<String> deps = engine.findEnabledDependents(mod.name);
                            if(!deps.isEmpty() && Vars.ui != null){
                                Vars.ui.showConfirm(
                                    HotwireI18n.tr("hotwire.deps.title", "Dependent Mods Active"),
                                    HotwireI18n.trf("hotwire.deps.confirm", "Mods depending on ''{0}'' are active: {1}.\nDisable them together?", mod.name, deps.toString(", ")),
                                    () -> {
                                        Seq<HotOperationResult> results = engine.hotDisableWithDependents(mod.name);
                                        if(!results.isEmpty()) updateBanner(results.peek());
                                        refreshActiveView();
                                    }
                                );
                            }else{
                                updateBanner(engine.hotDisable(mod.name));
                                refreshActiveView();
                            }
                        }else{
                            updateBanner(engine.hotEnable(mod.name));
                            refreshActiveView();
                        }
                    }).minWidth(148f);

                if(active){
                    ImageButton rBtn = actions.button(Icon.refresh, imgBtnStyle, 16f, () -> {
                        if(batchQueueMode){
                            engine.queueTask(PendingAction.RELOAD, mod.name);
                            setBannerText(HotwireI18n.trf("hotwire.banner.queued", "[#f59e0b]Queued {0} for ''{1}''[]", HotwireI18n.tr("hotwire.mods.reload", "Reload"), mod.name));
                        }else{
                            updateBanner(engine.hotReload(mod.name));
                        }
                        refreshActiveView();
                    }).size(40f, 36f).padLeft(6f).tooltip(HotwireI18n.tr("hotwire.tip.reload", "Hot-Reload from disk")).get();
                    rBtn.getImage().setScaling(Scaling.fit);
                    rBtn.getImageCell().size(18f);
                }

                ImageButton wBtn = actions.button(Icon.eye, watching ? imgBtnActiveStyle : imgBtnStyle, 16f, () -> {
                    if(watching){
                        engine.devWatcher().unwatch(mod.name);
                        setBannerText(HotwireI18n.trf("hotwire.banner.stopped_watching", "[#a1a1aa]Stopped watching ''{0}''[]", mod.name));
                    }else{
                        engine.devWatcher().watchInstalledMod(mod);
                        setBannerText(HotwireI18n.trf("hotwire.banner.watching", "[#10b981]Watching[] [#f4f4f5]{0}[]", mod.name));
                    }
                    refreshActiveView();
                }).size(40f, 36f).padLeft(6f).tooltip(watching
                    ? HotwireI18n.tr("hotwire.tip.unwatch", "Stop Dev Auto-Reload")
                    : HotwireI18n.tr("hotwire.tip.watch", "Watch for Dev Auto-Reload")).get();
                wBtn.getImage().setScaling(Scaling.fit);
                wBtn.getImageCell().size(18f);

                ImageButton iBtn = actions.button(Icon.info, imgBtnStyle, 16f, () -> {
                    inspectedModName = mod.name;
                    currentTab = Tab.JOURNAL;
                    rebuild();
                }).size(40f, 36f).padLeft(6f).tooltip(HotwireI18n.tr("hotwire.tip.journal", "Inspect RegistrationJournal")).get();
                iBtn.getImage().setScaling(Scaling.fit);
                iBtn.getImageCell().size(18f);

                ImageButton dBtn = actions.button(Icon.trash, imgBtnDangerStyle, 16f, () -> {
                    Vars.ui.showConfirm(
                        HotwireI18n.tr("hotwire.mods.confirm_remove_title", "Remove Mod"),
                        HotwireI18n.trf("hotwire.mods.confirm_remove_msg", "Unload and delete ''{0}''?", mod.name),
                        () -> {
                            updateBanner(engine.hotRemove(mod.name));
                            refreshActiveView();
                        }
                    );
                }).size(40f, 36f).padLeft(6f).tooltip(HotwireI18n.tr("hotwire.tip.delete", "Unload and Delete")).get();
                dBtn.getImage().setScaling(Scaling.fit);
                dBtn.getImageCell().size(18f);
            }).right();
        }).growX().row();
    }

    private void buildBrowseTab(Table root){
        root.table(borderedRect(BG_SURFACE, BORDER_HAIRLINE, 1f, 0f, 0f), tools -> {
            tools.left().margin(12f);

            tools.table(repoRow -> {
                repoRow.left();
                repoRow.add("[#a1a1aa]" + HotwireI18n.tr("hotwire.browse.repo", "GitHub Repo") + "[]").padRight(8f);
                TextField repoField = repoRow.field(directRepoInput, fieldStyle, s -> directRepoInput = s)
                    .height(36f).minWidth(160f).growX().get();
                repoField.setMessageText("owner/repo");

                iconTextButton(repoRow, HotwireI18n.tr("hotwire.browse.hot_install", "Hot-Install"), Icon.download, btnPrimaryStyle, ACCENT_FOCUS_SOFT, 16f, () -> {
                    if(directRepoInput == null || directRepoInput.trim().isEmpty()) return;
                    engine.downloader().downloadAndHotInstall(
                        directRepoInput.trim(),
                        st -> setBrowseStatus("[#34d399]" + st + "[]"),
                        res -> { updateBanner(res); setBrowseStatus(res.summary()); refreshActiveView(); }
                    );
                }).height(36f).minWidth(136f).padLeft(8f);

                iconTextButton(repoRow, HotwireI18n.tr("hotwire.browse.reload_index", "Reload Index"), Icon.refresh, btnDefaultStyle, TEXT_SECONDARY, 16f, () -> {
                    cachedCatalog = null;
                    fetchCatalog();
                }).height(36f).minWidth(136f).padLeft(8f);
            }).growX().row();

            tools.table(searchRow -> {
                searchRow.left().marginTop(8f);
                searchRow.image(Icon.zoom).color(TEXT_MUTED).size(20f).padRight(8f);
                TextField sf = searchRow.field(browseSearch, fieldStyle, s -> {
                    browseSearch = s;
                    rebuildBrowseList();
                }).height(36f).minWidth(0f).growX().get();
                activeSearchField = sf;
                sf.setMessageText(HotwireI18n.tr("hotwire.browse.search", "Search catalog"));

                Image sortIcon = new Image(browseSortStars ? Icon.star : Icon.list);
                sortIcon.setColor(TEXT_SECONDARY);
                sortIcon.setScaling(Scaling.fit);
                Label sortLabel = new Label(browseSortStars
                    ? HotwireI18n.tr("hotwire.browse.sort_stars", "Sort: Stars")
                    : HotwireI18n.tr("hotwire.browse.sort_recent", "Sort: Recent"));
                sortLabel.setColor(TEXT_PRIMARY);
                searchRow.button(b -> {
                    b.add(sortIcon).size(16f).padRight(8f);
                    b.add(sortLabel);
                }, btnDefaultStyle, () -> {
                    browseSortStars = !browseSortStars;
                    sortIcon.setDrawable(browseSortStars ? Icon.star : Icon.list);
                    sortLabel.setText(browseSortStars
                        ? HotwireI18n.tr("hotwire.browse.sort_stars", "Sort: Stars")
                        : HotwireI18n.tr("hotwire.browse.sort_recent", "Sort: Recent"));
                    rebuildBrowseList();
                }).height(36f).minWidth(144f).padLeft(8f);
            }).growX().row();

            browseStatusLabel = tools.add(browseStatus).left().wrap().minWidth(0f).growX().padTop(8f).get();
        }).growX().padBottom(8f).row();

        browseListTable = new Table();
        browseListTable.top().left();
        browseScrollPane = root.pane(paneStyle, browseListTable).grow().scrollX(false).get();
        browseScrollPane.setFadeScrollBars(false);
        root.row();

        rebuildBrowseList();
    }

    private void rebuildBrowseList(){
        if(browseListTable == null) return;
        float savedScrollY = browseScrollPane != null ? browseScrollPane.getScrollY() : 0f;

        browseListTable.clear();
        browseListTable.top().left().defaults().growX().padBottom(8f);

        if(cachedCatalog == null){
            browseListTable.add(catalogLoading
                ? HotwireI18n.tr("hotwire.browse.fetching", "[#34d399]Fetching catalog...[]")
                : "[#71717a]" + HotwireI18n.tr("hotwire.browse.not_loaded", "Catalog not loaded") + "[]").pad(20f);
            return;
        }

        Seq<ModListing> filtered = cachedCatalog.copy();
        String q = browseSearch == null ? "" : browseSearch.trim().toLowerCase();
        if(!q.isEmpty()){
            filtered.retainAll(m ->
                (m.name != null && Strings.stripColors(m.name).toLowerCase().contains(q)) ||
                (m.repo != null && m.repo.toLowerCase().contains(q)) ||
                (m.author != null && Strings.stripColors(m.author).toLowerCase().contains(q)) ||
                (m.description != null && Strings.stripColors(m.description).toLowerCase().contains(q))
            );
        }
        if(browseSortStars){
            filtered.sort(Structs.comparingInt(m -> -m.stars));
        }

        int limit = Math.min(filtered.size, 60);
        for(int i = 0; i < limit; i++){
            addCatalogCard(browseListTable, filtered.get(i));
        }
        if(filtered.size > limit){
            browseListTable.add("[#71717a]" + HotwireI18n.trf("hotwire.browse.showing_top", "Showing top {0} of {1} matches — refine search to narrow results", limit, filtered.size) + "[]").pad(12f);
        }

        if(browseScrollPane != null){
            browseScrollPane.layout();
            browseScrollPane.setScrollYForce(Math.min(savedScrollY, browseScrollPane.getMaxY()));
        }
    }

    private void addCatalogCard(Table parent, ModListing m){
        boolean installed = m.internalName != null && engine.findMod(m.internalName) != null;

        parent.table(borderedRect(BG_CARD, BORDER_HAIRLINE, 1f, 0f, 0f), card -> {
            card.left().margin(12f);
            card.table(info -> {
                info.left();
                String flags = (m.hasJava ? "[#34d399]" + HotwireI18n.tr("hotwire.badge.java", "Java") + "[] " : "")
                    + (m.hasScripts ? "[#f59e0b]" + HotwireI18n.tr("hotwire.badge.js", "JS") + "[] " : "");
                info.add(flags + "[#f4f4f5]" + clampText(m.name, 42) + "[]  [#71717a]" + m.repo + "[]")
                    .left().wrap().minWidth(0f).growX().row();
                info.add("[#a1a1aa]" + clampText(m.description, 128) + "[]").left().wrap().minWidth(0f).growX().padTop(4f);
            }).left().minWidth(0f).growX().padRight(8f);

            card.table(meta -> {
                meta.right();
                meta.image(Icon.star).color(TEXT_MUTED).size(16f).padRight(4f);
                meta.add("[#a1a1aa]" + m.stars + "[]").right();
            }).width(72f).padRight(8f);

            iconTextButton(card,
                installed ? HotwireI18n.tr("hotwire.browse.update_live", "Update Live") : HotwireI18n.tr("hotwire.browse.hot_install", "Hot-Install"),
                Icon.download,
                installed ? btnDefaultStyle : btnPrimaryStyle,
                installed ? TEXT_SECONDARY : ACCENT_FOCUS_SOFT,
                16f,
                () -> {
                    engine.downloader().downloadAndHotInstall(
                        m.repo,
                        st -> setBrowseStatus("[#34d399]" + st + "[]"),
                        res -> { updateBanner(res); setBrowseStatus(res.summary()); refreshActiveView(); }
                    );
                }).minWidth(136f).height(36f);
        }).growX().row();
    }

    private void buildDevTab(Table root){
        DevFileWatcher watcher = engine.devWatcher();

        root.table(borderedRect(BG_SURFACE, BORDER_HAIRLINE, 1f, 0f, 0f), hdr -> {
            hdr.left().margin(12f);
            hdr.add(HotwireI18n.tr("hotwire.dev.header", "[#10b981]Dev Mode Auto-Reload[] [#a1a1aa]— polls mod JAR/ZIP files every 1.2s and hot-reloads on rebuild[]"))
                .left().wrap().minWidth(0f).growX().row();

            hdr.table(row -> {
                row.left().marginTop(8f);
                CheckBox watchCheck = new CheckBox(HotwireI18n.tr("hotwire.dev.enable_watcher", "Enable FileWatcher"), checkStyle);
                watchCheck.getImageCell().size(20f).padRight(4f);
                watchCheck.setChecked(watcher.isEnabled());
                watchCheck.changed(() -> {
                    watcher.setEnabled(watchCheck.isChecked());
                    refreshHeaderStats();
                });
                row.add(watchCheck).padRight(16f);

                iconTextButton(row, HotwireI18n.tr("hotwire.dev.watch_external", "Watch External JAR"), Icon.folder, btnDefaultStyle, TEXT_SECONDARY, 16f, this::promptWatchExternal)
                    .height(36f).minWidth(200f);
                iconTextButton(row, HotwireI18n.tr("hotwire.dev.poll_now", "Poll Now"), Icon.refresh, btnDefaultStyle, TEXT_SECONDARY, 16f, () -> {
                    int n = watcher.pollOnce();
                    setBannerText(HotwireI18n.trf("hotwire.banner.polled", "[#34d399]Polled {0} changed file(s)[]", n));
                    rebuild();
                }).height(36f).minWidth(120f).padLeft(8f);
            }).left();
        }).growX().padBottom(8f).row();

        root.pane(paneStyle, p -> {
            p.top().left().defaults().growX().padBottom(8f);
            Seq<DevFileWatcher.WatchTarget> list = watcher.targets();
            if(list.isEmpty()){
                p.add("[#71717a]" + HotwireI18n.tr("hotwire.dev.empty", "No files watched yet. Select the eye icon in Mods or watch an external JAR above") + "[]")
                    .wrap().pad(20f);
                return;
            }

            for(int i = 0; i < list.size; i++){
                DevFileWatcher.WatchTarget t = list.get(i);
                p.table(borderedRect(BG_CARD, BORDER_HAIRLINE, 1f, 0f, 0f), card -> {
                    card.left().margin(12f);
                    card.table(info -> {
                        info.left();
                        info.add("[#34d399]" + HotwireI18n.tr("hotwire.dev.watching", "Watching") + "[]  [#f4f4f5]" + t.modName + "[]  [#a1a1aa]"
                            + HotwireI18n.trf("hotwire.dev.reloads", "{0} reloads", t.reloadCount) + "[]").left().row();
                        info.add("[#71717a]" + t.watchedFile.absolutePath() + "[]").left().wrap().minWidth(0f).growX().padTop(4f);
                    }).left().minWidth(0f).growX().padRight(8f);

                    iconTextButton(card, HotwireI18n.tr("hotwire.mods.reload", "Reload"), Icon.refresh, btnDefaultStyle, TEXT_SECONDARY, 16f, () -> {
                        HotOperationResult res = t.externalSource
                            ? engine.hotInstall(t.watchedFile)
                            : engine.hotReload(t.modName);
                        updateBanner(res);
                        rebuild();
                    }).height(36f).minWidth(104f).padLeft(8f);

                    iconTextButton(card, HotwireI18n.tr("hotwire.mods.unwatch", "Unwatch"), Icon.cancel, btnDefaultStyle, TEXT_SECONDARY, 16f, () -> {
                        watcher.unwatch(t.modName);
                        rebuild();
                    }).height(36f).minWidth(104f).padLeft(8f);
                }).growX().row();
            }
        }).grow().scrollX(false).row();
    }

    private Cell<Table> scrollableRowWithArrows(Table parent, arc.func.Cons<Table> contentBuilder, float height){
        return parent.table(wrap -> {
            ScrollPane[] paneRef = new ScrollPane[1];
            wrap.button(Icon.left, imgBtnStyle, 14f, () -> {
                if(paneRef[0] != null) paneRef[0].setScrollX(Math.max(0f, paneRef[0].getScrollX() - 200f));
            }).size(28f, height - 4f).padRight(4f);

            ScrollPane sp = wrap.pane(paneStyle, contentBuilder).height(height).minWidth(0f).growX().scrollY(false).get();
            sp.setFadeScrollBars(false);
            paneRef[0] = sp;

            wrap.button(Icon.right, imgBtnStyle, 14f, () -> {
                if(paneRef[0] != null) paneRef[0].setScrollX(Math.min(paneRef[0].getMaxX(), paneRef[0].getScrollX() + 200f));
            }).size(28f, height - 4f).padLeft(4f);
        }).minWidth(0f).growX();
    }

    private void buildJournalTab(Table root){
        root.table(borderedRect(BG_SURFACE, BORDER_HAIRLINE, 1f, 0f, 0f), sel -> {
            sel.left().margin(12f);
            sel.add("[#a1a1aa]" + HotwireI18n.tr("hotwire.journal.inspect_mod", "Inspect Mod") + "[]").padRight(8f);
            scrollableRowWithArrows(sel, chips -> {
                chips.left().defaults().height(32f).padRight(4f);
                Seq<LoadedMod> all = Vars.mods.getMods();
                for(int i = 0; i < all.size; i++){
                    LoadedMod m = all.get(i);
                    if(HotwireEngine.SELF_MOD_NAME.equals(m.name)) continue;
                    boolean selected = m.name.equals(inspectedModName);
                    TextButton cb = chips.button(m.name, btnTabStyle, () -> {
                        inspectedModName = m.name;
                        rebuild();
                    }).pad(0f, 12f, 0f, 12f).checked(selected).get();
                    if(cb.getLabel() != null) cb.getLabel().setWrap(false);
                }
            }, 40f);
        }).growX().padBottom(8f).row();

        root.pane(paneStyle, p -> {
            p.top().left().defaults().growX().padBottom(8f);

            if(inspectedModName != null){
                RegistrationJournal.ModRecord rec = engine.journal().get(inspectedModName);
                p.table(borderedRect(BG_CARD, BORDER_HAIRLINE, 1f, 0f, 0f), box -> {
                    box.left().margin(12f);
                    box.add("[#10b981]" + HotwireI18n.trf("hotwire.journal.title", "Journal: {0}", inspectedModName) + "[]").left().row();
                    if(rec == null){
                        box.add("[#71717a]" + HotwireI18n.tr("hotwire.journal.no_record", "No runtime hot-load record yet (startup-loaded mods still get ClassLoader/Content/Atlas fallback cleanup on Disable)") + "[]")
                            .left().wrap().minWidth(0f).growX().padTop(4f).row();
                    }else{
                        box.add("[#f4f4f5]" + HotwireI18n.trf("hotwire.journal.stats_ui",
                            "Events: {0}  |  Timers: {1}  |  UI: {2} (Menu={3}, Settings={4}, HUD={5}, Scene={6})",
                            rec.events.size, rec.timers.size, rec.totalUiCount(),
                            rec.menuButtons.size, rec.settingsCategories.size, rec.hudActors.size, rec.sceneActors.size) + "[]")
                            .left().wrap().minWidth(0f).growX().padTop(4f).row();
                        box.add("[#f4f4f5]" + HotwireI18n.trf("hotwire.journal.stats_content",
                            "Content: {0}  |  TechNodes: {1}  |  Sprites: {2} ({3} GPU page(s))  |  Bundles: {4}  |  FileTree: {5}",
                            rec.contents.size, rec.techNodes.size, rec.sprites.size, rec.ownedTextures.size,
                            rec.bundles.size, rec.treeFiles.size) + "[]")
                            .left().wrap().minWidth(0f).growX().padTop(4f).row();

                        if(!rec.contents.isEmpty()){
                            StringBuilder sb = new StringBuilder("[#a1a1aa]")
                                .append(HotwireI18n.tr("hotwire.journal.content_sample", "Content sample:"))
                                .append("[] ");
                            int lim = Math.min(rec.contents.size, 12);
                            for(int i = 0; i < lim; i++){
                                if(i > 0) sb.append(", ");
                                Content c = rec.contents.get(i);
                                sb.append(c instanceof MappableContent mc ? mc.name : c.toString());
                            }
                            if(rec.contents.size > lim){
                                sb.append(" ").append(HotwireI18n.trf("hotwire.journal.more", "(+{0} more)", rec.contents.size - lim));
                            }
                            box.add(sb.toString()).left().wrap().minWidth(0f).growX().padTop(4f).row();
                        }

                        if(!rec.faultHistory.isEmpty()){
                            box.add("[#ef4444]" + HotwireI18n.tr("hotwire.journal.fault_history", "Fault History") + "[]").left().padTop(8f).row();
                            for(int i = 0; i < rec.faultHistory.size; i++){
                                box.add("[#ef4444]• " + HotwireI18n.escapeMarkup(rec.faultHistory.get(i)) + "[]").left().wrap().minWidth(0f).growX().padTop(4f).row();
                            }
                        }
                        String fullTrace = engine.crashGuard().getLastStackTrace(inspectedModName);
                        if(fullTrace != null && !fullTrace.isEmpty()){
                            box.table(borderedRect(BG_INPUT, BORDER_ERR, 1f, 0f, 0f), traceBox -> {
                                traceBox.left().margin(8f);
                                traceBox.table(trHdr -> {
                                    trHdr.left();
                                    trHdr.add("[#ef4444]" + HotwireI18n.tr("hotwire.journal.stacktrace", "Full Stacktrace") + "[]").left().growX();
                                    trHdr.button(HotwireI18n.tr("hotwire.journal.copy_log", "Copy Log"), btnDefaultStyle, () -> {
                                        if(Core.app != null){
                                            Core.app.setClipboardText(fullTrace);
                                            setBannerText(HotwireI18n.tr("hotwire.journal.copied", "[#10b981]Stacktrace copied to clipboard[]"));
                                        }
                                    }).height(28f).minWidth(108f);
                                }).growX().row();
                                traceBox.add("[#a1a1aa]" + HotwireI18n.escapeMarkup(fullTrace) + "[]").left().wrap().minWidth(0f).growX().padTop(4f);
                            }).growX().padTop(8f).row();
                        }
                    }

                    // Risk scanner summary for inspected mod (#24)
                    LoadedMod inspectedMod = engine.findMod(inspectedModName);
                    if(inspectedMod != null && !HotwireEngine.SELF_MOD_NAME.equals(inspectedModName)){
                        ModRiskScanner.RiskReport rep = ModRiskScanner.scan(inspectedMod);
                        String rc = rep.level == ModRiskScanner.RiskLevel.HIGH ? "#ef4444"
                            : (rep.level == ModRiskScanner.RiskLevel.MEDIUM ? "#f59e0b" : "#10b981");
                        box.add("[" + rc + "]" + HotwireI18n.trf("hotwire.journal.risk",
                            "Risk Scan: {0} ({1} classes, {2} scripts)", rep.level.name(), rep.scannedClasses, rep.scannedScripts)
                            + "[]  [#a1a1aa]" + (rep.flags.isEmpty() ? "clean" : rep.summaryBadges()) + "[]")
                            .left().wrap().minWidth(0f).growX().padTop(8f).row();
                        if(!rep.singleSlotHooks.isEmpty()){
                            box.add("[#71717a]" + HotwireI18n.tr("hotwire.journal.hooks", "Hooks:") + " " + rep.singleSlotHooks.toString(", ") + "[]")
                                .left().wrap().minWidth(0f).growX().padTop(2f).row();
                        }
                        if(!rep.compatIssues.isEmpty()){
                            for(int ci = 0; ci < rep.compatIssues.size; ci++){
                                box.add("[#f59e0b]• " + HotwireI18n.escapeMarkup(rep.compatIssues.get(ci)) + "[]")
                                    .left().wrap().minWidth(0f).growX().padTop(2f).row();
                            }
                        }
                    }
                }).growX().row();
            }

            // Cross-mod conflicts panel (#25)
            Seq<ModConflictDetector.Conflict> conflicts = ModConflictDetector.detect(Vars.mods.getMods(), true);
            if(!conflicts.isEmpty()){
                p.table(borderedRect(BG_CARD, BORDER_ERR, 1f, 0f, 0f), cBox -> {
                    cBox.left().margin(12f);
                    cBox.add("[#f59e0b]" + HotwireI18n.trf("hotwire.conflicts.title", "Active Mod Conflicts ({0})", conflicts.size) + "[]").left().row();
                    for(int i = 0; i < conflicts.size; i++){
                        cBox.add("[#a1a1aa]• " + conflicts.get(i).toString() + "[]").left().wrap().minWidth(0f).growX().padTop(4f).row();
                    }
                }).growX().row();
            }

            p.table(borderedRect(BG_SURFACE, BORDER_HAIRLINE, 1f, 0f, 0f), logBox -> {
                logBox.left().margin(12f);
                logBox.table(lHdr -> {
                    lHdr.left();
                    lHdr.add("[#a1a1aa]" + HotwireI18n.trf("hotwire.journal.audit_log", "Session Audit Log ({0})", engine.history().size) + "[]").left().minWidth(0f).growX();
                    TextButton bAll = lHdr.button("ALL", btnTabStyle, () -> { journalLevelFilter = 0; rebuild(); }).height(34f).minWidth(68f).checked(journalLevelFilter == 0).padLeft(4f).get();
                    TextButton bWarn = lHdr.button("WARN", btnTabStyle, () -> { journalLevelFilter = 1; rebuild(); }).height(34f).minWidth(82f).checked(journalLevelFilter == 1).padLeft(4f).get();
                    TextButton bErr = lHdr.button("ERR", btnTabStyle, () -> { journalLevelFilter = 2; rebuild(); }).height(34f).minWidth(68f).checked(journalLevelFilter == 2).padLeft(4f).get();
                    TextButton bAudit = lHdr.button("Audit", btnDefaultStyle, () -> {
                        Seq<String> leaks = GlobalStateAuditor.auditAllUnloaded(Vars.mods, engine.journal());
                        if(leaks.isEmpty()){
                            setBannerText("[#10b981]Audit clean: 0 lingering global references[]");
                        }else{
                            setBannerText("[#f59e0b]Audit found " + leaks.size + " leak(s): " + HotwireI18n.escapeMarkup(leaks.first()) + "[]");
                        }
                    }).height(34f).minWidth(86f).padLeft(8f).get();
                    TextButton bExp = lHdr.button(HotwireI18n.tr("hotwire.journal.export", "Export"), btnDefaultStyle, () -> {
                        StringBuilder dump = new StringBuilder();
                        Seq<HotOperationResult> allH = engine.history();
                        for(int i = 0; i < allH.size; i++) dump.append(allH.get(i).summary()).append('\n');
                        if(Core.app != null) Core.app.setClipboardText(dump.toString());
                        setBannerText(HotwireI18n.tr("hotwire.journal.exported", "[#10b981]Session log copied to clipboard[]"));
                    }).height(34f).minWidth(116f).padLeft(8f).get();
                    if(bAll.getLabel() != null) bAll.getLabel().setWrap(false);
                    if(bWarn.getLabel() != null) bWarn.getLabel().setWrap(false);
                    if(bErr.getLabel() != null) bErr.getLabel().setWrap(false);
                    if(bAudit.getLabel() != null) bAudit.getLabel().setWrap(false);
                    if(bExp.getLabel() != null) bExp.getLabel().setWrap(false);
                }).growX().row();
                Seq<HotOperationResult> hist = engine.history();
                if(hist.isEmpty()){
                    logBox.add("[#71717a]" + HotwireI18n.tr("hotwire.journal.no_ops", "No operations recorded") + "[]").left().padTop(4f);
                }else{
                    int shown = 0;
                    for(int i = hist.size - 1; i >= 0; i--){
                        HotOperationResult r = hist.get(i);
                        boolean isErr = !r.success;
                        boolean isWarn = r.worldReloadRecommended || (r.warnings != null && !r.warnings.isEmpty());
                        if(journalLevelFilter == 1 && !isErr && !isWarn) continue;
                        if(journalLevelFilter == 2 && !isErr) continue;
                        String c = isErr ? "#ef4444" : (isWarn ? "#f59e0b" : "#34d399");
                        logBox.add("[" + c + "]• " + HotwireI18n.escapeMarkup(r.summary()) + "[]").left().wrap().minWidth(0f).growX().padTop(4f).row();
                        shown++;
                    }
                    if(shown == 0){
                        logBox.add("[#71717a]" + HotwireI18n.tr("hotwire.journal.no_ops", "No matching entries") + "[]").left().padTop(4f);
                    }
                }
            }).growX().row();
        }).grow().scrollX(false).row();
    }

    private void showReportBugDialog(){
        BugReporter.Snapshot snap = BugReporter.captureSnapshot(engine, inspectedModName);
        BaseDialog rd = new BaseDialog(HotwireI18n.tr("hotwire.report.title", "Report Bug"), createDialogStyle()){
            {
                titleTable.setBackground(solidRect(BG_SURFACE, 0f, 0f));
                titleTable.margin(8f, 12f, 4f, 12f);
                title.setColor(TEXT_PRIMARY);
                if(titleImage != null){
                    titleImage.setColor(BORDER_HAIRLINE);
                    Cell<?> imgCell = titleTable.getCell(titleImage);
                    if(imgCell != null){
                        imgCell.height(1f).pad(4f, 0f, 0f, 0f);
                    }
                }
            }
        };
        rd.addCloseListener();

        String[] msgHolder = {""};
        boolean proxyReady = BugReporter.isValidProxyUrl(BugReporter.getProxyUrl());
        float dialogW = Math.min(680f, Math.max(460f, Core.graphics.getWidth() / Scl.scl() - 48f));

        rd.cont.table(borderedRect(BG_WINDOW, BORDER_HAIRLINE, 1f, 0f, 0f), body -> {
            body.left().margin(16f).defaults().growX();
            body.add("[#a1a1aa]Mindustry: [#f4f4f5]" + HotwireI18n.escapeMarkup(snap.mindustryVersion)
                + "[]   |   [#a1a1aa]Mods: [#f4f4f5]" + snap.modCount + "[]   |   [#a1a1aa]OS: [#f4f4f5]" + HotwireI18n.escapeMarkup(snap.os) + "[]")
                .left().wrap().minWidth(0f).growX().padBottom(10f).row();

            TextArea desc = new TextArea("", fieldStyle);
            desc.setMessageText(HotwireI18n.tr("hotwire.report.placeholder", "What happened? Steps to reproduce..."));
            desc.changed(() -> msgHolder[0] = desc.getText());
            body.add(desc).height(130f).minWidth(0f).growX().padBottom(10f).row();

            Label statusLbl = body.add(proxyReady
                ? "[#10b981]Discord proxy ready — or open directly on GitHub[]"
                : "[#71717a]Discord proxy not configured yet. Use GitHub Issues or Copy Report.[]")
                .left().wrap().minWidth(0f).growX().padBottom(12f).get();
            body.row();

            body.table(btns -> {
                btns.left().defaults().height(42f).padRight(8f);
                TextButton ghBtn = btns.button(HotwireI18n.tr("hotwire.report.github", "Open on GitHub"), btnPrimaryStyle, () -> {
                    BugReporter.openGitHubIssue(snap, msgHolder[0]);
                    statusLbl.setText("[#10b981]Opened pre-filled GitHub Issue in browser[]");
                }).minWidth(176f).get();
                if(ghBtn.getLabel() != null) ghBtn.getLabel().setWrap(false);

                TextButton discordBtn = btns.button(HotwireI18n.tr("hotwire.report.discord", "Send to Discord"), btnDefaultStyle, () -> {
                    statusLbl.setText("[#34d399]Sending report...[]");
                    BugReporter.sendToProxy(snap, msgHolder[0], statusLbl::setText);
                }).minWidth(176f).get();
                if(discordBtn.getLabel() != null) discordBtn.getLabel().setWrap(false);
                discordBtn.setDisabled(!proxyReady);

                TextButton copyBtn = btns.button(HotwireI18n.tr("hotwire.report.copy", "Copy Report"), btnDefaultStyle, () -> {
                    if(Core.app != null){
                        Core.app.setClipboardText(snap.toMarkdownReport(msgHolder[0]));
                        statusLbl.setText("[#10b981]Report copied to clipboard[]");
                    }
                }).minWidth(148f).get();
                if(copyBtn.getLabel() != null) copyBtn.getLabel().setWrap(false);
            }).left().growX().row();
        }).width(dialogW);

        rd.buttons.button("@back", btnDefaultStyle, rd::hide).size(150f, 44f);
        rd.show();
    }
}
