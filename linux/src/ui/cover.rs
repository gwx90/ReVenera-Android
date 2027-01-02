//! Negotiate the height from the space FlowBox assigns to a book. The PDF
//! texture can then arrive asynchronously without changing the grid geometry.
use super::*;
use gtk::subclass::prelude::*;

mod imp {
    use super::*;

    #[derive(Default)]
    pub struct Cover;

    #[glib::object_subclass]
    impl ObjectSubclass for Cover {
        const NAME: &'static str = "ReVeneraCover";
        type Type = super::Cover;
        type ParentType = gtk::Widget;
    }

    impl ObjectImpl for Cover {
        fn dispose(&self) {
            if let Some(child) = self.obj().first_child() {
                child.unparent();
            }
        }
    }

    impl WidgetImpl for Cover {
        fn request_mode(&self) -> gtk::SizeRequestMode {
            gtk::SizeRequestMode::HeightForWidth
        }

        fn measure(&self, orientation: gtk::Orientation, width: i32) -> (i32, i32, i32, i32) {
            if orientation == Horizontal {
                (108, 150, -1, -1)
            } else {
                let width = if width < 0 { 150 } else { width.min(200) };
                let height = (width * 4 + 1) / 3;
                (height, height, -1, -1)
            }
        }

        fn size_allocate(&self, width: i32, height: i32, baseline: i32) {
            if let Some(child) = self.obj().first_child() {
                child.allocate(width.min(200), height, baseline, None);
            }
        }
    }
}

glib::wrapper! {
    pub struct Cover(ObjectSubclass<imp::Cover>) @extends gtk::Widget,
        @implements gtk::Accessible, gtk::Buildable, gtk::ConstraintTarget;
}

impl Cover {
    pub fn initials(title: &str) -> Self {
        let avatar = adw::Avatar::new(56, Some(title), true);
        avatar.set_valign(gtk::Align::Center);
        avatar.set_vexpand(true);
        let panel = gtk::Box::new(Vertical, 0);
        panel.add_css_class("cover");
        panel.append(&avatar);
        Self::new(panel.upcast_ref())
    }

    pub fn new(content: &gtk::Widget) -> Self {
        let cover: Self = glib::Object::new();
        content.set_parent(&cover);
        cover
    }
}
