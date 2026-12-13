// mudif-settings — إعدادات نظام مضيف
// Clean-room rewrite (2026-12-13) for F-Droid source availability.
// Spec recovered from the shipped binary's observable behavior:
// Qt6 tabbed settings window writing LXQt/pcmanfm-qt/qterminal configs,
// wallpaper picker, desktop icon size, terminal font size, keyboard
// auto-repeat (XkbSetAutoRepeatRate), mouse left-handed mapping
// (XGetPointerMapping/XSetPointerMapping).
// License: MIT (Mudif project).
#include <QApplication>
#include <QCheckBox>
#include <QDir>
#include <QFile>
#include <QFormLayout>
#include <QHBoxLayout>
#include <QLabel>
#include <QListWidget>
#include <QMainWindow>
#include <QPushButton>
#include <QSettings>
#include <QSlider>
#include <QSpinBox>
#include <QStatusBar>
#include <QTabWidget>
#include <QVBoxLayout>
#include <QWidget>

#include <X11/Xlib.h>
#include <X11/XKBlib.h>

namespace {
QString home() { return QDir::homePath(); }
QString mudifConf() { return home() + "/.config/mudif/user-settings.conf"; }
QString pcmanfmConf() { return home() + "/.config/pcmanfm-qt/lxqt/settings.conf"; }
QString qterminalConf() { return home() + "/.config/qterminal.org/qterminal.ini"; }
QString wallpaperIndex() { return home() + "/.config/mudif/wallpaper-index"; }

const QStringList kWallpapers = {
    "/usr/share/mudif/wallpapers/wallpaper-1.jpg",
    "/usr/share/mudif/wallpapers/wallpaper-2.jpg",
    "/usr/share/mudif/wallpapers/wallpaper-3.jpg",
    "/usr/share/mudif/wallpapers/wallpaper-4.jpg",
};
} // namespace

class SettingsWindow : public QMainWindow {
public:
    SettingsWindow() {
        setWindowTitle(QStringLiteral("إعدادات نظام مضيف"));
        auto *tabs = new QTabWidget(this);
        tabs->addTab(buildAppearanceTab(), QStringLiteral("المظهر"));
        tabs->addTab(buildTerminalTab(), QStringLiteral("الطرفية"));
        tabs->addTab(buildInputTab(), QStringLiteral("الإدخال"));
        setCentralWidget(tabs);
        resize(720, 520);
        load();
    }

private:
    QListWidget *wallpaperList_ = nullptr;
    QSlider *iconSize_ = nullptr;
    QSpinBox *fontSize_ = nullptr;
    QSpinBox *repeatDelay_ = nullptr;
    QSpinBox *repeatInterval_ = nullptr;
    QCheckBox *leftHanded_ = nullptr;

    QWidget *buildAppearanceTab() {
        auto *page = new QWidget;
        auto *layout = new QVBoxLayout(page);
        layout->addWidget(new QLabel(QStringLiteral("خلفية سطح المكتب")));
        wallpaperList_ = new QListWidget;
        for (const QString &path : kWallpapers)
            wallpaperList_->addItem(QFileInfo(path).fileName());
        layout->addWidget(wallpaperList_);
        auto *form = new QFormLayout;
        iconSize_ = new QSlider(Qt::Horizontal);
        iconSize_->setRange(24, 96);
        form->addRow(QStringLiteral("حجم أيقونات سطح المكتب"), iconSize_);
        layout->addLayout(form);
        auto *apply = new QPushButton(QStringLiteral("تطبيق"));
        connect(apply, &QPushButton::clicked, this, [this] { applyAppearance(); });
        layout->addWidget(apply);
        return page;
    }

    QWidget *buildTerminalTab() {
        auto *page = new QWidget;
        auto *form = new QFormLayout(page);
        fontSize_ = new QSpinBox;
        fontSize_->setRange(8, 32);
        form->addRow(QStringLiteral("حجم خط الطرفية"), fontSize_);
        auto *apply = new QPushButton(QStringLiteral("تطبيق"));
        connect(apply, &QPushButton::clicked, this, [this] { applyTerminal(); });
        form->addRow(apply);
        return page;
    }

    QWidget *buildInputTab() {
        auto *page = new QWidget;
        auto *form = new QFormLayout(page);
        repeatDelay_ = new QSpinBox;
        repeatDelay_->setRange(100, 1000);
        repeatDelay_->setSuffix(" ms");
        form->addRow(QStringLiteral("تأخير تكرار المفاتيح"), repeatDelay_);
        repeatInterval_ = new QSpinBox;
        repeatInterval_->setRange(10, 200);
        repeatInterval_->setSuffix(" ms");
        form->addRow(QStringLiteral("سرعة تكرار المفاتيح"), repeatInterval_);
        leftHanded_ = new QCheckBox(QStringLiteral("فأرة لليد اليسرى"));
        form->addRow(leftHanded_);
        auto *apply = new QPushButton(QStringLiteral("تطبيق"));
        connect(apply, &QPushButton::clicked, this, [this] { applyInput(); });
        form->addRow(apply);
        return page;
    }

    void load() {
        QSettings mudif(mudifConf(), QSettings::IniFormat);
        iconSize_->setValue(mudif.value("DesktopIconSize", 48).toInt());
        fontSize_->setValue(mudif.value("fontSize", 12).toInt());
        repeatDelay_->setValue(mudif.value("delay", 500).toInt());
        repeatInterval_->setValue(mudif.value("interval", 30).toInt());
        leftHanded_->setChecked(mudif.value("leftHanded", false).toBool());
        QFile index(wallpaperIndex());
        if (index.open(QIODevice::ReadOnly)) {
            const int row = QString::fromUtf8(index.readAll()).trimmed().toInt();
            if (row >= 0 && row < wallpaperList_->count())
                wallpaperList_->setCurrentRow(row);
        }
    }

    void saveMudif() {
        QDir().mkpath(home() + "/.config/mudif");
        QSettings mudif(mudifConf(), QSettings::IniFormat);
        mudif.setValue("DesktopIconSize", iconSize_->value());
        mudif.setValue("fontSize", fontSize_->value());
        mudif.setValue("delay", repeatDelay_->value());
        mudif.setValue("interval", repeatInterval_->value());
        mudif.setValue("leftHanded", leftHanded_->isChecked());
    }

    void applyAppearance() {
        const int row = wallpaperList_->currentRow();
        if (row >= 0 && row < kWallpapers.size()) {
            QDir().mkpath(home() + "/.config/pcmanfm-qt/lxqt");
            QSettings pcmanfm(pcmanfmConf(), QSettings::IniFormat);
            pcmanfm.beginGroup("Desktop");
            pcmanfm.setValue("Wallpaper", kWallpapers[row]);
            pcmanfm.endGroup();
            QDir().mkpath(home() + "/.config/mudif");
            QFile index(wallpaperIndex());
            if (index.open(QIODevice::WriteOnly | QIODevice::Truncate))
                index.write(QByteArray::number(row));
        }
        saveMudif();
        statusBar()->showMessage(QStringLiteral("تم تطبيق المظهر"), 3000);
    }

    void applyTerminal() {
        QDir().mkpath(home() + "/.config/qterminal.org");
        QSettings qterminal(qterminalConf(), QSettings::IniFormat);
        qterminal.beginGroup("General");
        qterminal.setValue("fontSize", fontSize_->value());
        qterminal.endGroup();
        saveMudif();
        statusBar()->showMessage(QStringLiteral("تم تطبيق الطرفية"), 3000);
    }

    void applyInput() {
        if (Display *display = XOpenDisplay(nullptr)) {
            XkbSetAutoRepeatRate(display, XkbUseCoreKbd,
                                 static_cast<unsigned>(repeatDelay_->value()),
                                 static_cast<unsigned>(repeatInterval_->value()));
            unsigned char map[16];
            const int count = XGetPointerMapping(display, map, 16);
            if (count >= 3) {
                const bool swapped = map[0] == 3 && map[2] == 1;
                if (leftHanded_->isChecked() != swapped) {
                    std::swap(map[0], map[2]);
                    XSetPointerMapping(display, map, count);
                }
            }
            XFlush(display);
            XCloseDisplay(display);
        }
        saveMudif();
        statusBar()->showMessage(QStringLiteral("تم تطبيق الإدخال"), 3000);
    }
};

int main(int argc, char *argv[]) {
    QApplication app(argc, argv);
    SettingsWindow window;
    window.show();
    return app.exec();
}
