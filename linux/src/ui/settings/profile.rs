use super::*;
use crate::{
    library::Mode,
    preferences::{Language, Profile, Theme},
};

const START: [Section; 7] = [
    Section::Home,
    Section::Favorites,
    Section::Explore,
    Section::Categories,
    Section::Updates,
    Section::Local,
    Section::History,
];
const FONTS: [u8; 3] = [100, 115, 130];
const TIMEOUTS: [u8; 4] = [5, 10, 20, 30];
const ADVANCE: [u8; 5] = [0, 5, 10, 15, 30];
const LANGUAGES: [Language; 4] = [
    Language::System,
    Language::Simplified,
    Language::Traditional,
    Language::English,
];
const THEMES: [Theme; 3] = [Theme::System, Theme::Light, Theme::Dark];

pub(super) struct Editor {
    start: adw::ComboRow,
    theme: adw::ComboRow,
    font: adw::ComboRow,
    language: adw::ComboRow,
    motion: adw::SwitchRow,
    device: adw::ComboRow,
    advance: adw::ComboRow,
    tap: adw::SwitchRow,
    reverse: adw::SwitchRow,
    double: adw::SwitchRow,
    numbers: adw::SwitchRow,
    chapters: adw::SwitchRow,
    marks: adw::SwitchRow,
    blocked: adw::EntryRow,
    comments: adw::EntryRow,
    conceal: adw::SwitchRow,
    timeout: adw::ComboRow,
    offline: adw::SwitchRow,
    clear: adw::SwitchRow,
}
fn index<T: PartialEq>(values: &[T], current: T, default: u32) -> u32 {
    values
        .iter()
        .position(|v| *v == current)
        .map_or(default, |i| i as u32)
}

impl Editor {
    pub(super) fn add(ui: &Rc<Ui>, page: &adw::PreferencesPage) -> Rc<Self> {
        let group = |name: &str| {
            let group = adw::PreferencesGroup::builder().title(name).build();
            page.add(&group);
            group
        };
        let combo = |group: &adw::PreferencesGroup, title: &str, values: &[&str]| {
            let row = adw::ComboRow::builder()
                .title(title)
                .model(&gtk::StringList::new(values))
                .build();
            group.add(&row);
            row
        };
        let toggle = |group: &adw::PreferencesGroup, title: &str| {
            let row = adw::SwitchRow::builder().title(title).build();
            group.add(&row);
            row
        };
        let data = group("数据管理");
        data.set_description(Some("备份、恢复与应用锁独立生效。请先保存其他更改。"));
        data.add(&ui.action(
            "备份与同步",
            "导出或合并书库备份，配置 WebDAV。",
            "folder-remote-symbolic",
            Ui::backup,
        ));
        let display = group("界面");
        let mut starts = vec!["上次打开的页面"];
        starts.extend(START.map(|v| v.item().1));
        let start = combo(&display, "启动页", &starts);
        let theme = combo(&display, "外观", &["跟随系统", "浅色", "深色"]);
        let font = combo(&display, "文字大小", &["100%", "115%", "130%"]);
        let language = combo(
            &display,
            "界面语言（重启生效）",
            &["跟随系统", "简体中文", "繁體中文", "English"],
        );
        let motion = toggle(&display, "减少动态效果");
        let read = group("翻页与手势");
        let mut modes = vec!["使用全局阅读方式"];
        modes.extend(Mode::ALL.map(Mode::label));
        let device = combo(&read, "本机阅读方式", &modes);
        device.set_subtitle("单本设置优先于本机和全局设置。");
        let clear = toggle(&read, "保存时清除所有单本阅读方式");
        let advance = combo(
            &read,
            "自动翻页",
            &["关闭", "每 5 秒", "每 10 秒", "每 15 秒", "每 30 秒"],
        );
        let tap = toggle(&read, "轻点两侧翻页");
        let reverse = toggle(&read, "反转点按方向");
        tap.bind_property("active", &reverse, "sensitive")
            .sync_create()
            .build();
        let double = toggle(&read, "双击切换缩放");
        let numbers = toggle(&read, "显示阅读页码");
        let filter = group("浏览与过滤");
        filter.set_description(Some("过滤多个关键词时用逗号分隔，仅影响在线浏览。"));
        let chapters = toggle(&filter, "默认倒序显示章节");
        let marks = toggle(&filter, "标记已读作品");
        let blocked = adw::EntryRow::builder().title("屏蔽书名或作者").build();
        let comments = adw::EntryRow::builder().title("屏蔽评论关键词").build();
        filter.add(&blocked);
        filter.add(&comments);
        let network = group("网络");
        network.set_description(Some("使用系统网络环境。离线时仍可阅读已下载内容。"));
        let offline = toggle(&network, "离线模式");
        let timeout = combo(&network, "请求超时", &["5 秒", "10 秒", "20 秒", "30 秒"]);
        let privacy = group("隐私与安全");
        let conceal = toggle(&privacy, "窗口失去焦点时隐藏内容");
        privacy.add(&ui.action(
            "设置或更改应用锁",
            "开启后启动和切回应用时需要密码。",
            "system-lock-screen-symbolic",
            |ui| ui.password_settings(false),
        ));
        privacy.add(&ui.action(
            "关闭应用锁",
            "需要验证当前密码。",
            "changes-allow-symbolic",
            |ui| {
                if ui.privacy.enabled() {
                    ui.password_settings(true)
                } else {
                    ui.toast("应用锁已关闭。")
                }
            },
        ));
        let editor = Rc::new(Self {
            start,
            theme,
            font,
            language,
            motion,
            device,
            clear,
            advance,
            tap,
            reverse,
            double,
            numbers,
            chapters,
            marks,
            blocked,
            comments,
            conceal,
            timeout,
            offline,
        });
        editor.fill(&ui.library.borrow().state.profile);
        editor
    }
    fn fill(&self, p: &Profile) {
        self.start
            .set_selected(p.start.map_or(0, |s| 1 + index(&START, s, 0)));
        self.theme.set_selected(index(&THEMES, p.theme, 0));
        self.language.set_selected(index(&LANGUAGES, p.language, 0));
        self.font.set_selected(index(&FONTS, p.font, 0));
        self.motion.set_active(p.reduce_motion);
        self.device
            .set_selected(p.device_mode.map_or(0, |m| 1 + m as u32));
        self.advance
            .set_selected(index(&ADVANCE, p.auto_seconds, 0));
        self.tap.set_active(p.tap);
        self.reverse.set_active(p.reverse_tap);
        self.double.set_active(p.double_zoom);
        self.numbers.set_active(p.show_number);
        self.chapters.set_active(p.reverse_chapters);
        self.marks.set_active(p.marks);
        self.blocked.set_text(&p.blocked);
        self.comments.set_text(&p.blocked_comments);
        self.conceal.set_active(p.conceal);
        self.timeout.set_selected(index(&TIMEOUTS, p.timeout, 1));
        self.offline.set_active(p.offline);
    }
    pub(super) fn reset(&self) {
        self.fill(&Profile::default());
        self.clear.set_active(true);
    }
    pub(super) fn apply(&self, p: &mut Profile) {
        p.start = self
            .start
            .selected()
            .checked_sub(1)
            .map(|i| START[i as usize]);
        p.theme = THEMES[self.theme.selected() as usize];
        p.font = FONTS[self.font.selected() as usize];
        p.language = LANGUAGES[self.language.selected() as usize];
        p.reduce_motion = self.motion.is_active();
        p.device_mode = self
            .device
            .selected()
            .checked_sub(1)
            .map(|i| Mode::ALL[i as usize]);
        if self.clear.is_active() {
            p.overrides.clear();
        }
        p.auto_seconds = ADVANCE[self.advance.selected() as usize];
        p.tap = self.tap.is_active();
        p.reverse_tap = self.reverse.is_active();
        p.double_zoom = self.double.is_active();
        p.show_number = self.numbers.is_active();
        p.reverse_chapters = self.chapters.is_active();
        p.marks = self.marks.is_active();
        p.blocked = self.blocked.text().trim().into();
        p.blocked_comments = self.comments.text().trim().into();
        p.conceal = self.conceal.is_active();
        p.timeout = TIMEOUTS[self.timeout.selected() as usize];
        p.offline = self.offline.is_active();
    }
}

impl Ui {
    pub(in crate::ui) fn apply_appearance(&self) {
        let lib = self.library.borrow();
        let p = &lib.state.profile;
        adw::StyleManager::default().set_color_scheme(match p.theme {
            Theme::Light => adw::ColorScheme::ForceLight,
            Theme::Dark => adw::ColorScheme::ForceDark,
            Theme::System => adw::ColorScheme::Default,
        });
        if let Some(settings) = gtk::Settings::default() {
            if p.reduce_motion {
                settings.set_gtk_enable_animations(false);
            } else {
                settings.reset_property("gtk-enable-animations");
            }
        }
        for size in [115, 130] {
            let class = format!("font-{size}");
            if p.font == size {
                self.window.add_css_class(&class);
            } else {
                self.window.remove_css_class(&class);
            }
        }
    }
}
