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
const FILTERS: [&str; 4] = ["", "zh", "en", "ja"];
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
    favorites: adw::SwitchRow,
    cards: adw::ComboRow,
    filter_language: adw::ComboRow,
    ranking_first: adw::SwitchRow,
    show_comments: adw::SwitchRow,
    long_zoom: adw::SwitchRow,
    bookmark: adw::SwitchRow,
    limit_width: adw::SwitchRow,
    blocked: adw::EntryRow,
    comments: adw::EntryRow,
    conceal: adw::SwitchRow,
    private_reading: adw::SwitchRow,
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
        let data = group(tr("数据管理"));
        data.set_description(Some(tr("备份、恢复与应用锁独立生效。请先保存其他更改。")));
        data.add(&ui.action(
            tr("备份与同步"),
            tr("导出或合并书库备份，配置 WebDAV。"),
            "folder-remote-symbolic",
            Ui::backup,
        ));
        data.add(&ui.action(
            tr("存储与缓存"),
            tr("管理下载与临时文件，不影响已有收藏。"),
            "drive-harddisk-symbolic",
            |ui| ui.select(Section::Downloads),
        ));
        let display = group(tr("界面"));
        let mut starts = vec![tr("上次打开的页面")];
        starts.extend(START.map(|v| v.item().1));
        let start = combo(&display, tr("启动页"), &starts);
        let theme = combo(
            &display,
            tr("外观"),
            &[tr("跟随系统"), tr("浅色"), tr("深色")],
        );
        let font = combo(&display, tr("文字大小"), &["100%", "115%", "130%"]);
        let language = combo(
            &display,
            tr("界面语言（重启生效）"),
            &[tr("跟随系统"), "简体中文", "繁體中文", "English"],
        );
        let motion = toggle(&display, tr("减少动态效果"));
        let read = group(tr("翻页与手势"));
        let mut modes = vec![tr("使用全局阅读方式")];
        modes.extend(Mode::ALL.map(Mode::label));
        let device = combo(&read, tr("本机阅读方式"), &modes);
        device.set_subtitle(tr("单本设置优先于本机和全局设置。"));
        let clear = toggle(&read, tr("保存时清除所有单本阅读方式"));
        let advance = combo(
            &read,
            tr("自动翻页"),
            &[
                tr("关闭"),
                tr("每 5 秒"),
                tr("每 10 秒"),
                tr("每 15 秒"),
                tr("每 30 秒"),
            ],
        );
        let tap = toggle(&read, tr("轻点两侧翻页"));
        let reverse = toggle(&read, tr("反转点按方向"));
        tap.bind_property("active", &reverse, "sensitive")
            .sync_create()
            .build();
        let double = toggle(&read, tr("双击切换缩放"));
        let bookmark = toggle(&read, tr("双击收藏当前页"));
        bookmark
            .bind_property("active", &double, "sensitive")
            .invert_boolean()
            .sync_create()
            .build();
        let long_zoom = toggle(&read, tr("长按临时放大"));
        let limit_width = toggle(&read, tr("限制页面宽度"));
        let numbers = toggle(&read, tr("显示阅读页码"));
        let filter = group(tr("浏览与过滤"));
        filter.set_description(Some(tr("过滤多个关键词时用逗号分隔，仅影响在线浏览。")));
        let cards = combo(
            &filter,
            tr("在线漫画布局"),
            &[tr("封面与作者"), tr("紧凑网格"), tr("单列列表")],
        );
        let filter_language = combo(
            &filter,
            tr("默认搜索语言"),
            &[tr("全部语言"), tr("中文"), tr("英语"), tr("日语")],
        );
        filter_language.set_subtitle(tr("仅对提供语言筛选的漫画源生效。"));
        let ranking_first = toggle(&filter, tr("优先显示排行榜"));
        let favorites = toggle(&filter, tr("标记已收藏作品"));
        let show_comments = toggle(&filter, tr("显示详情页评论"));
        let chapters = toggle(&filter, tr("默认倒序显示章节"));
        let marks = toggle(&filter, tr("标记已读作品"));
        let blocked = adw::EntryRow::builder()
            .title(tr("屏蔽书名、作者、简介或标签"))
            .build();
        let comments = adw::EntryRow::builder().title(tr("屏蔽评论关键词")).build();
        filter.add(&blocked);
        filter.add(&comments);
        let network = group(tr("网络"));
        network.set_description(Some(tr("使用系统网络环境。离线时仍可阅读已下载内容。")));
        let offline = toggle(&network, tr("离线模式"));
        let timeout = combo(
            &network,
            tr("请求超时"),
            &[tr("5 秒"), tr("10 秒"), tr("20 秒"), tr("30 秒")],
        );
        let privacy = group(tr("隐私与安全"));
        let conceal = toggle(&privacy, tr("窗口失去焦点时隐藏内容"));
        privacy.add(&ui.action(
            tr("设置或更改应用锁"),
            tr("开启后启动和切回应用时需要密码。"),
            "system-lock-screen-symbolic",
            |ui| ui.password_settings(false),
        ));
        privacy.add(&ui.action(
            tr("关闭应用锁"),
            tr("需要验证当前密码。"),
            "changes-allow-symbolic",
            |ui| {
                if ui.privacy.enabled() {
                    ui.password_settings(true)
                } else {
                    ui.toast(tr("应用锁已关闭。"))
                }
            },
        ));
        let private_reading = toggle(&privacy, tr("私密阅读"));
        private_reading.set_subtitle(tr("暂停记录阅读进度和搜索内容，不调整收藏顺序。"));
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
            cards,
            filter_language,
            ranking_first,
            favorites,
            show_comments,
            long_zoom,
            bookmark,
            limit_width,
            blocked,
            comments,
            conceal,
            private_reading,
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
        self.cards.set_selected(p.cards.min(2).into());
        self.filter_language
            .set_selected(index(&FILTERS, p.search_language.as_str(), 0));
        self.ranking_first.set_active(p.ranking_first);
        self.favorites.set_active(p.favorite_marks);
        self.show_comments.set_active(p.comments);
        self.long_zoom.set_active(p.long_zoom);
        self.bookmark.set_active(p.bookmark_double);
        self.limit_width.set_active(p.limit_width);
        self.blocked.set_text(&p.blocked);
        self.comments.set_text(&p.blocked_comments);
        self.conceal.set_active(p.conceal);
        self.private_reading.set_active(p.private_reading);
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
        p.cards = self.cards.selected() as u8;
        p.search_language = FILTERS[self.filter_language.selected() as usize].into();
        p.ranking_first = self.ranking_first.is_active();
        p.favorite_marks = self.favorites.is_active();
        p.comments = self.show_comments.is_active();
        p.long_zoom = self.long_zoom.is_active();
        p.bookmark_double = self.bookmark.is_active();
        p.limit_width = self.limit_width.is_active();
        p.blocked = self.blocked.text().trim().into();
        p.blocked_comments = self.comments.text().trim().into();
        p.conceal = self.conceal.is_active();
        p.private_reading = self.private_reading.is_active();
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
