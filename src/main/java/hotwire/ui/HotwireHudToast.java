package hotwire.ui;

import arc.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.scene.actions.*;
import arc.scene.event.*;
import arc.scene.style.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import mindustry.gen.*;

import hotwire.core.*;

/**
 * Matte Black &amp; Emerald stacked HUD toast queue shown in bottom-right whenever HotWire
 * completes a background operation (Dev Mode auto-reload, GitHub live install, CrashGuard
 * quarantine). Keeps up to {@value #MAX_TOASTS} concurrent toasts so rapid errors never overwrite
 * each other (#50).
 */
public final class HotwireHudToast{

    private static final int MAX_TOASTS = 4;
    private static final Color BG_TOAST = Color.valueOf("111114");
    private static final Color BORDER_HAIRLINE = new Color(1f, 1f, 1f, 0.08f);
    private static final Color ACCENT_OK = Color.valueOf("10b981");
    private static final Color ACCENT_WARN = Color.valueOf("f59e0b");
    private static final Color ACCENT_ERR = Color.valueOf("ef4444");

    private volatile Thread uiThread;
    private Table stackRoot;
    private final Seq<Table> activeCards = new Seq<>();

    public HotwireHudToast(){
        if(Core.scene != null && Core.scene.root != null){
            this.uiThread = Thread.currentThread();
        }else if(Core.app != null){
            Core.app.post(() -> {
                if(this.uiThread == null) this.uiThread = Thread.currentThread();
            });
        }
    }

    public void show(HotOperationResult res){
        if(res == null || Core.app == null) return;
        if(Core.settings != null && !Core.settings.getBool("hotwire-toasts", true)) return;

        Color accent = !res.success ? ACCENT_ERR : (res.worldReloadRecommended ? ACCENT_WARN : ACCENT_OK);
        String hex = !res.success ? "#ef4444" : (res.worldReloadRecommended ? "#f59e0b" : "#10b981");

        showMessage("[" + hex + "]Live Mod Manager[]  [#f4f4f5]" + HotwireI18n.escapeMarkup(res.summary()) + "[]", accent);
    }

    public void showMessage(String markup, Color accent){
        if(Core.app == null) return;
        if(uiThread == null || Thread.currentThread() != uiThread){
            Core.app.post(() -> {
                if(uiThread == null) uiThread = Thread.currentThread();
                showMessageOnUiThread(markup, accent);
            });
            return;
        }
        showMessageOnUiThread(markup, accent);
    }

    private void ensureStackRoot(){
        if(stackRoot != null && stackRoot.parent == Core.scene.root) return;
        stackRoot = new Table();
        stackRoot.setFillParent(true);
        stackRoot.bottom().right().marginBottom(80f).marginRight(16f);
        stackRoot.touchable = Touchable.disabled;
        Core.scene.add(stackRoot);
    }

    private void showMessageOnUiThread(String markup, Color accent){
        if(Core.scene == null || Core.scene.root == null) return;
        ensureStackRoot();

        // Prune removed cards
        for(int i = activeCards.size - 1; i >= 0; i--){
            if(activeCards.get(i).parent == null){
                activeCards.remove(i);
            }
        }
        while(activeCards.size >= MAX_TOASTS){
            Table oldest = activeCards.remove(0);
            oldest.remove();
        }

        Color barColor = accent != null ? accent : ACCENT_OK;
        Drawable cardFrame = toastFrameDrawable();
        Drawable bar = ((TextureRegionDrawable)Tex.whiteui).tint(barColor);

        Table card = new Table(cardFrame);
        card.touchable = Touchable.disabled;
        card.margin(1f);
        card.image(bar).width(4f).growY();
        card.add(markup).pad(8f, 12f, 8f, 12f).maxWidth(520f).wrap().left();
        card.color.a = 0f;

        activeCards.add(card);
        rebuildStackLayout();

        card.actions(
            Actions.fadeIn(0.16f),
            Actions.delay(3.8f),
            Actions.fadeOut(0.28f),
            Actions.run(() -> {
                activeCards.remove(card, true);
                card.remove();
                rebuildStackLayout();
            })
        );
    }

    private void rebuildStackLayout(){
        if(stackRoot == null) return;
        stackRoot.clearChildren();
        stackRoot.bottom().right();
        for(int i = 0; i < activeCards.size; i++){
            stackRoot.add(activeCards.get(i)).right().padTop(6f).row();
        }
    }

    private static Drawable toastFrameDrawable(){
        return new BaseDrawable(){
            @Override
            public void draw(float x, float y, float width, float height){
                if(Tex.whiteui == null) return;
                Color prev = Draw.getColor();
                float pr = prev.r, pg = prev.g, pb = prev.b, pa = prev.a;

                Draw.color(BG_TOAST.r, BG_TOAST.g, BG_TOAST.b, BG_TOAST.a * pa);
                Tex.whiteui.draw(x, y, width, height);

                if(width >= 2f && height >= 2f){
                    Draw.color(BORDER_HAIRLINE.r, BORDER_HAIRLINE.g, BORDER_HAIRLINE.b, BORDER_HAIRLINE.a * pa);
                    Tex.whiteui.draw(x, y, width, 1f);
                    Tex.whiteui.draw(x, y + height - 1f, width, 1f);
                    Tex.whiteui.draw(x, y + 1f, 1f, height - 2f);
                    Tex.whiteui.draw(x + width - 1f, y + 1f, 1f, height - 2f);
                }
                Draw.color(pr, pg, pb, pa);
            }

            @Override
            public void draw(float x, float y, float originX, float originY, float width, float height, float scaleX, float scaleY, float rotation){
                draw(x, y, width * scaleX, height * scaleY);
            }
        };
    }
}
