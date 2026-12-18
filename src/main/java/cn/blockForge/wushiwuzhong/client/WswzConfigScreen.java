package cn.blockforge.wushiwuzhong.client;

import cn.blockforge.wushiwuzhong.config.WswzConfig;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.util.List;

/**
 * 无始无终 · 功能配置面板（纯 Java 暗色面板）。
 *
 * <p>左侧分类、右侧开关/文本值行、滚轮滚动。布尔项点一下切换；文本项点一下在底部编辑
 * （回车确认 / ESC 取消）。面板包含本体开关以及 JavaAgent、底层全部功能开关。</p>
 */
public class WswzConfigScreen extends Screen {

    private static final int ROW_HEIGHT = 27;
    private static final int CAT_HEIGHT = 18;
    private static final int ACCENT = 0xFF7A5CFF;

    private int panelX;
    private int panelY;
    private int panelW;
    private int panelH;
    private int rightX;
    private int rightW;
    private int listTop;
    private int listBottom;
    private double scroll;
    private double catScroll;
    private int selectedCategory;
    private EditBox editBox;
    private String editingKey;
    private String notice = "";
    private int buttonY;

    public WswzConfigScreen() {
        super(Component.literal("无始无终 · 控制台"));
    }

    @Override
    protected void init() {
        panelW = Math.min(540, this.width - 30);
        panelH = Math.min(340, this.height - 30);
        panelX = (this.width - panelW) / 2;
        panelY = (this.height - panelH) / 2;
        rightX = panelX + 146;
        rightW = panelW - 158;
        listTop = panelY + 48;
        listBottom = panelY + panelH - 40;
        buttonY = panelY + panelH - 28;
        addRenderableWidget(Button.builder(Component.literal("清除黑名单"), b -> {
                    WswzConfig.clearBlacklist();
                    notice = "黑名单已清除";
                })
                .bounds(panelX + panelW - 292, buttonY, 88, 20).build());
        addRenderableWidget(Button.builder(Component.literal("重载配置"), b -> {
                    WswzConfig.load();
                    clampScroll();
                    notice = "配置已重载";
                })
                .bounds(panelX + panelW - 196, buttonY, 88, 20).build());
        addRenderableWidget(Button.builder(Component.literal("保存并关闭"), b -> this.onClose())
                .bounds(panelX + panelW - 102, buttonY, 92, 20).build());
        editBox = new EditBox(this.font, rightX, panelY + panelH - 58, rightW, 16, Component.literal("值"));
        editBox.setMaxLength(512);
        editBox.setVisible(false);
        addRenderableWidget(editBox);
        clampScroll();
    }

    private List<WswzConfig.Setting> currentSettings() {
        List<String> labels = WswzConfig.categories();
        if (selectedCategory < 0 || selectedCategory >= labels.size()) {
            selectedCategory = 0;
        }
        return WswzConfig.byCategory(WswzConfig.categoryKey(labels.get(selectedCategory)));
    }

    private List<WswzConfig.TextSetting> currentTextSettings() {
        List<String> labels = WswzConfig.categories();
        if (selectedCategory < 0 || selectedCategory >= labels.size()) {
            selectedCategory = 0;
        }
        return WswzConfig.textByCategory(WswzConfig.categoryKey(labels.get(selectedCategory)));
    }

    private int totalRows() {
        return currentSettings().size() + currentTextSettings().size();
    }

    private int visibleRows() {
        return Math.max(1, (listBottom - listTop) / ROW_HEIGHT);
    }

    private int maxScroll() {
        return Math.max(0, totalRows() - visibleRows());
    }

    private void clampScroll() {
        scroll = Math.max(0, Math.min(scroll, maxScroll()));
    }

    private void commitEdit() {
        if (editingKey != null && editBox != null) {
            WswzConfig.setText(editingKey, editBox.getValue());
            endEdit();
        }
    }

    private void cancelEdit() {
        if (editingKey != null) {
            endEdit();
        }
    }

    private void endEdit() {
        editingKey = null;
        if (editBox != null) {
            editBox.setVisible(false);
            editBox.setFocused(false);
        }
        this.setFocused((GuiEventListener) null);
    }

    private void beginEdit(WswzConfig.TextSetting setting) {
        commitEdit();
        editingKey = setting.key();
        editBox.setValue(WswzConfig.getText(setting.key()));
        editBox.setVisible(true);
        editBox.setFocused(true);
        this.setFocused(editBox);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, this.width, this.height, 0xB0000000);
        graphics.fill(panelX, panelY, panelX + panelW, panelY + panelH, 0xF014161C);
        graphics.fill(panelX, panelY, panelX + panelW, panelY + 2, ACCENT);
        graphics.drawString(this.font, "无始无终 · 控制台", panelX + 14, panelY + 12, 0xFFFFFF, false);
        graphics.drawString(this.font, "开关点一下立即生效；文本项点一下编辑（回车确认）", panelX + 14, panelY + 27, 0x8C93A8, false);
        graphics.drawString(this.font, "Void", panelX + panelW - 56, panelY + 12, 0xFFB070FF, false);
        if (editingKey != null) {
            graphics.drawString(this.font, "编辑: " + editingKey + "（回车确认 / ESC 取消）",
                    rightX, listTop - 12, 0xFFB9C0D4, false);
        } else if (!notice.isEmpty()) {
            graphics.drawString(this.font, notice, rightX, listTop - 12, 0xFF3FBF7F, false);
        }

        List<String> labels = WswzConfig.categories();
        int catVisible = Math.max(1, (listBottom - listTop) / CAT_HEIGHT);
        int catStart = (int) Math.round(catScroll);
        graphics.enableScissor(panelX + 8, listTop, panelX + 140, listBottom);
        for (int i = catStart; i < Math.min(labels.size(), catStart + catVisible); i++) {
            boolean selected = i == selectedCategory;
            int x = panelX + 10;
            int y = listTop + (i - catStart) * CAT_HEIGHT;
            graphics.fill(x, y, x + 126, y + 16, selected ? 0xFF2A2E40 : 0x00000000);
            if (selected) {
                graphics.fill(x, y, x + 2, y + 16, ACCENT);
            }
            graphics.drawString(this.font, labels.get(i), x + 8, y + 4, selected ? 0xFFFFFF : 0x9AA0B4, false);
        }
        graphics.disableScissor();

        List<WswzConfig.Setting> bools = currentSettings();
        List<WswzConfig.TextSetting> texts = currentTextSettings();
        int total = bools.size() + texts.size();
        int start = (int) Math.round(scroll);
        graphics.enableScissor(rightX, listTop, rightX + rightW, listBottom);
        for (int i = start; i < Math.min(total, start + visibleRows()); i++) {
            int y = listTop + (i - start) * ROW_HEIGHT;
            graphics.fill(rightX, y + 1, rightX + rightW, y + ROW_HEIGHT - 2, 0xFF1C1F2C);
            if (i < bools.size()) {
                WswzConfig.Setting setting = bools.get(i);
                boolean enabled = WswzConfig.isEnabled(setting.key());
                graphics.drawString(this.font, setting.label(), rightX + 8, y + 4, 0xFFFFFF, false);
                String desc = this.font.plainSubstrByWidth(setting.description(), rightW - 64);
                graphics.drawString(this.font, desc, rightX + 8, y + 15, 0x7E8599, false);
                int pillX = rightX + rightW - 44;
                int pillY = y + 6;
                graphics.fill(pillX, pillY, pillX + 38, pillY + 14, enabled ? 0xFF3FBF7F : 0xFF3A3F52);
                graphics.drawString(this.font, enabled ? "开" : "关", pillX + 13, pillY + 3, 0xFFFFFF, false);
            } else {
                WswzConfig.TextSetting setting = texts.get(i - bools.size());
                String value = WswzConfig.getText(setting.key());
                graphics.drawString(this.font, setting.label(), rightX + 8, y + 4, 0xFFFFFF, false);
                String desc = this.font.plainSubstrByWidth(setting.description(), rightW - 152);
                graphics.drawString(this.font, desc, rightX + 8, y + 15, 0x7E8599, false);
                int boxX = rightX + rightW - 128;
                int boxW = 120;
                graphics.fill(boxX, y + 5, boxX + boxW, y + 21, 0xFF2A2E40);
                String shown = value.isEmpty() ? "（空）" : value;
                shown = this.font.plainSubstrByWidth(shown, boxW - 8);
                graphics.drawString(this.font, shown, boxX + 4, y + 9, 0xFFB9C0D4, false);
            }
        }
        graphics.disableScissor();

        if (total > visibleRows()) {
            int barX = rightX + rightW + 3;
            int barH = listBottom - listTop;
            int thumbH = Math.max(12, barH * visibleRows() / total);
            int thumbY = listTop + (barH - thumbH) * start / Math.max(1, total - visibleRows());
            graphics.fill(barX, listTop, barX + 2, listBottom, 0xFF232637);
            graphics.fill(barX, thumbY, barX + 2, thumbY + thumbH, ACCENT);
        }
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (editingKey != null && editBox != null && editBox.isMouseOver(mouseX, mouseY)) {
            return super.mouseClicked(mouseX, mouseY, button);
        }
        if (editingKey != null) {
            commitEdit();
        }
        List<String> labels = WswzConfig.categories();
        int catVisible = Math.max(1, (listBottom - listTop) / CAT_HEIGHT);
        if (mouseX >= panelX + 8 && mouseX <= panelX + 140 && mouseY >= listTop && mouseY < listBottom) {
            int index = (int) ((mouseY - listTop) / CAT_HEIGHT) + (int) Math.round(catScroll);
            if (index >= 0 && index < labels.size()) {
                selectedCategory = index;
                scroll = 0;
                return true;
            }
            return true;
        }
        if (mouseX >= rightX && mouseX <= rightX + rightW && mouseY >= listTop && mouseY < listBottom) {
            List<WswzConfig.Setting> bools = currentSettings();
            List<WswzConfig.TextSetting> texts = currentTextSettings();
            int total = bools.size() + texts.size();
            int index = (int) ((mouseY - listTop) / ROW_HEIGHT) + (int) Math.round(scroll);
            if (index >= 0 && index < total) {
                if (index < bools.size()) {
                    WswzConfig.toggle(bools.get(index).key());
                } else {
                    beginEdit(texts.get(index - bools.size()));
                }
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (editingKey != null) {
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                commitEdit();
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                cancelEdit();
                return true;
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (mouseX < rightX) {
            int catVisible = Math.max(1, (listBottom - listTop) / CAT_HEIGHT);
            int maxCat = Math.max(0, WswzConfig.categories().size() - catVisible);
            catScroll = Math.max(0, Math.min(maxCat, catScroll - delta));
        } else {
            scroll -= delta;
            clampScroll();
        }
        return true;
    }

    @Override
    public void onClose() {
        commitEdit();
        WswzConfig.save();
        super.onClose();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
