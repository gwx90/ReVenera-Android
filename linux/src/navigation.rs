use crate::browse::{Reading, View, Work};
use serde::{Deserialize, Serialize};
use std::{cell::RefCell, rc::Rc};

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum Section {
    #[default]
    Home,
    Favorites,
    Explore,
    Categories,
    Local,
    History,
    Updates,
    Pictures,
    Downloads,
    Sources,
    Settings,
}

// One catalog for the sidebar, shortcuts and accessible names.
pub const MENU: &[(Section, &str, &str)] = &[
    (Section::Home, "首页", "user-home-symbolic"),
    (Section::Favorites, "收藏", "starred-symbolic"),
    (Section::Explore, "发现", "find-location-symbolic"),
    (Section::Categories, "分类", "view-grid-symbolic"),
    (Section::Local, "本地漫画", "folder-symbolic"),
    (
        Section::History,
        "阅读历史",
        "document-open-recent-symbolic",
    ),
    (Section::Updates, "追更", "view-refresh-symbolic"),
    (Section::Pictures, "图片收藏", "folder-pictures-symbolic"),
    (Section::Downloads, "下载", "folder-download-symbolic"),
    (Section::Sources, "管理漫画源", "network-server-symbolic"),
    (Section::Settings, "设置", "preferences-system-symbolic"),
];

impl Section {
    pub fn item(self) -> (Self, &'static str, &'static str) {
        let &(section, name, icon) = MENU.iter().find(|item| item.0 == self).unwrap();
        (section, crate::i18n::tr(name), icon)
    }
}

#[derive(Clone, Debug, PartialEq)]
pub enum Page {
    List(Section),
    Search(String),
    Details(String),
    Source(String),
    SourceSettings(String),
    Reading(String, u32),
    Online(Work),
    // A tag can lead to a category outside the source's regular picker.
    TagCategory {
        key: String,
        script: String,
        title: String,
    },
    OnlineRead(Reading),
}

#[derive(Clone)]
pub struct Place {
    pub page: Page,
    pub section: Section,
    pub offset: f64,
    pub batch: usize,
    pub browse: Rc<RefCell<View>>,
    pub focus: Option<String>,
}

pub struct Navigation {
    pub page: Page,
    pub section: Section,
    pub history: Vec<Place>,
    pub batch: usize,
    pub browse: Rc<RefCell<View>>,
}

impl Navigation {
    pub fn new(section: Section) -> Self {
        Self {
            page: Page::List(section),
            section,
            history: vec![],
            batch: 0,
            browse: Rc::default(),
        }
    }

    // Search is a destination of its own. Its previous sidebar section is
    // retained for Back and window restoration, but is not the current view.
    pub fn searching(&self) -> bool {
        std::iter::once(&self.page)
            .chain(self.history.iter().rev().map(|place| &place.page))
            .find_map(|page| match page {
                Page::Search(_) => Some(true),
                Page::List(_) | Page::Source(_) | Page::SourceSettings(_) => Some(false),
                _ => None,
            })
            .unwrap_or(false)
    }

    pub fn open(&mut self, page: Page, offset: f64, focus: Option<String>) {
        // The same keyword can be followed as a tag on a different source.
        if page == self.page && !matches!(page, Page::Search(_)) {
            return;
        }
        self.history.push(Place {
            section: self.section,
            page: std::mem::replace(&mut self.page, page),
            offset,
            batch: std::mem::take(&mut self.batch),
            browse: std::mem::take(&mut self.browse),
            focus,
        });
        if let Page::List(section) = self.page {
            self.section = section;
        }
        if self.history.len() > 64 {
            self.history.remove(0);
        }
    }

    pub fn back(&mut self) -> Option<Place> {
        let place = self.history.pop()?;
        self.page = place.page.clone();
        self.section = place.section;
        self.batch = place.batch;
        self.browse = place.browse.clone();
        Some(place)
    }
}

#[test]
fn return_through_search_keeps_focus_and_section() {
    let mut nav = Navigation::new(Section::Local);
    nav.open(Page::Search("远".into()), 0., None);
    nav.batch = 2;
    nav.open(
        Page::Details("远行.pdf".into()),
        120.,
        Some("远行.pdf".into()),
    );
    assert!(nav.searching());
    nav.open(Page::List(Section::Settings), 0., None);
    assert!(!nav.searching());
    nav.back().unwrap();
    assert!(nav.searching());
    assert_eq!(nav.section, Section::Local);
    let found = nav.back().unwrap();
    assert_eq!(found.offset, 120.);
    assert_eq!(nav.batch, 2);
    assert_eq!(found.focus.as_deref(), Some("远行.pdf"));
    assert_eq!(nav.page, Page::Search("远".into()));
}
