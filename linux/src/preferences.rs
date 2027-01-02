//! Device choices are never serialized directly into a portable backup.
use crate::{library::Mode, navigation::Section};
use ring::{
    pbkdf2,
    rand::{SecureRandom, SystemRandom},
};
use serde::{Deserialize, Serialize};
use std::{
    collections::BTreeMap,
    io::{self, Write},
    num::NonZeroU32,
    path::Path,
};

#[derive(Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Theme {
    #[default]
    System,
    Light,
    Dark,
}

#[derive(Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum Language {
    #[default]
    System,
    Simplified,
    Traditional,
    English,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct Profile {
    pub start: Option<Section>,
    pub theme: Theme,
    pub language: Language,
    pub reduce_motion: bool,
    pub font: u8,
    pub device_mode: Option<Mode>,
    pub overrides: BTreeMap<String, Mode>,
    pub auto_seconds: u8,
    pub tap: bool,
    pub reverse_tap: bool,
    pub double_zoom: bool,
    pub show_number: bool,
    pub reverse_chapters: bool,
    pub marks: bool,
    pub favorite_marks: bool,
    pub cards: u8,
    pub search_language: String,
    pub ranking_first: bool,
    pub comments: bool,
    pub long_zoom: bool,
    pub bookmark_double: bool,
    pub limit_width: bool,
    pub blocked: String,
    pub blocked_comments: String,
    pub conceal: bool,
    pub private_reading: bool,
    pub offline: bool,
    pub timeout: u8,
    pub exclusions: Vec<String>,
}

impl Default for Profile {
    fn default() -> Self {
        Self {
            start: None,
            theme: Theme::System,
            language: Language::System,
            reduce_motion: false,
            font: 100,
            device_mode: None,
            overrides: BTreeMap::new(),
            auto_seconds: 0,
            tap: false,
            reverse_tap: false,
            double_zoom: true,
            show_number: true,
            reverse_chapters: false,
            marks: true,
            favorite_marks: true,
            cards: 0,
            search_language: String::new(),
            ranking_first: false,
            comments: true,
            long_zoom: false,
            bookmark_double: false,
            limit_width: false,
            blocked: String::new(),
            blocked_comments: String::new(),
            conceal: false,
            private_reading: false,
            offline: false,
            timeout: 10,
            exclusions: vec![],
        }
    }
}

impl Profile {
    pub fn start_page(&self, previous: Section) -> Section {
        match self.start.unwrap_or(previous) {
            Section::Settings => Section::Home,
            other => other,
        }
    }
    pub fn reader(&self, id: &str, global: Mode) -> Mode {
        revenera_core::reader_layers(
            vec![Some(global)],
            vec![self.device_mode],
            vec![self.overrides.get(id).copied()],
        )[0]
        .expect("global mode")
    }
    pub fn blocked(&self, text: &str, comment: bool) -> bool {
        let words = if comment {
            &self.blocked_comments
        } else {
            &self.blocked
        };
        if words.trim().is_empty() {
            return false;
        }
        let lower = text.to_lowercase();
        words
            .split([',', '，', '\n'])
            .map(str::trim)
            .any(|word| !word.is_empty() && lower.contains(&word.to_lowercase()))
    }
}

// A separate, local verifier protects the UI even if Library.json is missing,
// unsupported, or restored from a backup. The library files are not encrypted.
#[derive(Clone, Default)]
pub enum Guard {
    #[default]
    Off,
    Enabled {
        salt: [u8; 16],
        verifier: [u8; 32],
    },
    Invalid,
}

const COST: NonZeroU32 = NonZeroU32::new(600_000).unwrap();
const KDF: pbkdf2::Algorithm = pbkdf2::PBKDF2_HMAC_SHA256;

impl Guard {
    pub fn read(file: &Path) -> Self {
        match std::fs::read(file) {
            Ok(data) if data.len() == 49 && data[0] == 1 => Self::Enabled {
                salt: data[1..17].try_into().unwrap(),
                verifier: data[17..].try_into().unwrap(),
            },
            Err(e) if e.kind() == io::ErrorKind::NotFound => Self::Off,
            _ => Self::Invalid,
        }
    }
    pub fn enabled(&self) -> bool {
        !matches!(self, Self::Off)
    }
    pub fn accepts(&self, password: &str) -> bool {
        match self {
            Self::Off => true,
            Self::Invalid => false,
            Self::Enabled { salt, verifier } => {
                pbkdf2::verify(KDF, COST, salt, password.as_bytes(), verifier).is_ok()
            }
        }
    }
    pub fn change(file: &Path, current: &str, new: &str) -> Result<Self, &'static str> {
        let old = Self::read(file);
        if !old.accepts(current) {
            return Err("当前密码不正确。");
        }
        let failed = "无法保存应用锁，请检查文件权限。";
        if new.is_empty() {
            if old.enabled() {
                std::fs::remove_file(file).map_err(|_| failed)?;
            }
            return Ok(Self::Off);
        }
        if new.trim().chars().count() < 8 || new.len() > 1024 {
            return Err("请使用至少 8 个字符的密码。");
        }
        let mut salt = [0; 16];
        SystemRandom::new().fill(&mut salt).map_err(|_| failed)?;
        let mut verifier = [0; 32];
        pbkdf2::derive(KDF, COST, &salt, new.as_bytes(), &mut verifier);
        let write = || -> io::Result<()> {
            let mut tmp = tempfile::NamedTempFile::new_in(file.parent().unwrap())?;
            tmp.write_all(&[1])?;
            tmp.write_all(&salt)?;
            tmp.write_all(&verifier)?;
            tmp.as_file().sync_all()?;
            tmp.persist(file)?;
            Ok(())
        };
        write().map_err(|_| failed)?;
        Ok(Self::Enabled { salt, verifier })
    }
}
#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn startup_and_reader_precedence_support_reset() {
        let mut prefs = Profile::default();
        let global = Mode::RightToLeft;
        assert_eq!(prefs.start_page(Section::History), Section::History);
        prefs.start = Some(Section::Favorites);
        assert_eq!(prefs.start_page(Section::Home), Section::Favorites);
        assert_eq!(prefs.reader("one", global), global);
        prefs.device_mode = Some(Mode::Vertical);
        prefs.overrides.insert("one".into(), Mode::PagedVertical);
        assert_eq!(prefs.reader("one", global), Mode::PagedVertical);
        assert_eq!(prefs.reader("two", global), Mode::Vertical);
        prefs.overrides.remove("one");
        assert_eq!(prefs.reader("one", global), Mode::Vertical);
        prefs.device_mode = None;
        assert_eq!(prefs.reader("one", global), global);
    }

    #[test]
    fn independent_app_lock_survives_restart_and_fails_closed() {
        let dir = tempfile::tempdir().unwrap();
        let file = dir.path().join("lock");
        assert!(matches!(Guard::read(&file), Guard::Off));
        let locked = Guard::change(&file, "", "test passphrase").unwrap();
        assert!(locked.enabled());
        assert!(!locked.accepts("wrong"));
        assert!(Guard::change(&file, "wrong", "").is_err());
        assert!(Guard::read(&file).accepts("test passphrase"));
        Guard::change(&file, "test passphrase", "").unwrap();
        assert!(matches!(Guard::read(&file), Guard::Off));
        std::fs::write(&file, b"broken").unwrap();
        let invalid = Guard::read(&file);
        assert!(invalid.enabled());
        assert!(!invalid.accepts(""));
    }
}
