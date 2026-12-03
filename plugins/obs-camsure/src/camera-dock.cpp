// SPDX-License-Identifier: GPL-2.0-or-later
#include "camera-dock.hpp"

#include <obs-frontend-api.h>
#include <obs.hpp>

#include <QApplication>
#include <QComboBox>
#include <QFrame>
#include <QHBoxLayout>
#include <QHideEvent>
#include <QLabel>
#include <QPushButton>
#include <QScrollArea>
#include <QShowEvent>
#include <QSignalBlocker>
#include <QSlider>
#include <QTimer>
#include <QVBoxLayout>

#include <algorithm>
#include <cmath>
#include <cstring>
#include <limits>
#include <map>
#include <utility>
#include <vector>

namespace camsure {
namespace {
constexpr char dock_id[] = "camsure-cameras";
constexpr int zoom_units = 100;
bool dock_registered = false;

QString wb_label(const std::string &id)
{
	if (id == "auto") return QStringLiteral("Auto");
	if (id == "incandescent") return QStringLiteral("Bulbs");
	if (id == "fluorescent") return QStringLiteral("Fluorescent");
	if (id == "warm_fluorescent") return QStringLiteral("Warm Fluo");
	if (id == "daylight") return QStringLiteral("Daylight");
	if (id == "cloudy") return QStringLiteral("Cloudy");
	if (id == "shade") return QStringLiteral("Shade");
	if (id == "manual") return QStringLiteral("Kelvin");
	return QString::fromStdString(id);
}

QString ab_label(const std::string &id)
{
	if (id == "auto") return QStringLiteral("Auto");
	if (id == "50hz") return QStringLiteral("50 Hz");
	if (id == "60hz") return QStringLiteral("60 Hz");
	if (id == "off") return QStringLiteral("Off");
	return QString::fromStdString(id);
}

QString stab_label(const std::string &id)
{
	if (id == "default") return QStringLiteral("Default");
	if (id == "on") return QStringLiteral("On");
	if (id == "off") return QStringLiteral("Off");
	return QString::fromStdString(id);
}

QString shutter_text(int64_t ns)
{
	if (ns <= 0) return QStringLiteral("—");
	if (ns < 1'000'000'000LL)
		return QStringLiteral("1/%1s").arg(int64_t(std::llround(1'000'000'000.0 / double(ns))));
	return QStringLiteral("%1s").arg(double(ns) / 1'000'000'000.0, 0, 'f', 2);
}

int log_to_pos(double value, double minimum, double maximum)
{
	if (maximum <= minimum || value <= minimum) return 0;
	if (value >= maximum) return 1000;
	const double pos = 1000.0 * std::log(value / minimum) / std::log(maximum / minimum);
	return std::clamp(int(std::lround(pos)), 0, 1000);
}

double pos_to_log(int pos, double minimum, double maximum)
{
	if (pos <= 0 || maximum <= minimum) return minimum;
	if (pos >= 1000) return maximum;
	return std::clamp(std::exp(std::log(minimum) + (double(pos) / 1000.0) * std::log(maximum / minimum)), minimum, maximum);
}

class CameraRow final : public QFrame {
	std::string uuid;
	QLabel *name = new QLabel(this);
	QLabel *tally = new QLabel(this);
	QPushButton *identify = new QPushButton(QStringLiteral("Identify"), this);
	QPushButton *dim_btn = new QPushButton(QStringLiteral("Dim"), this);
	QPushButton *controls_toggle = new QPushButton(QStringLiteral("Controls"), this);

	QLabel *connection = new QLabel(this);
	QLabel *health = new QLabel(this);
	QLabel *microphone = new QLabel(this);
	QSlider *zoom = new QSlider(Qt::Horizontal, this);
	QLabel *zoom_readout = new QLabel(this);

	QWidget *drawer = new QWidget(this);

	QWidget *focus_box = new QWidget(drawer);
	QPushButton *af_btn = new QPushButton(QStringLiteral("AF"), focus_box);
	QPushButton *focus_lock_btn = new QPushButton(QStringLiteral("Lock"), focus_box);
	QSlider *focus_slider = new QSlider(Qt::Horizontal, focus_box);
	QLabel *focus_readout = new QLabel(focus_box);

	QWidget *exposure_box = new QWidget(drawer);
	QPushButton *exp_mode_btn = new QPushButton(QStringLiteral("Mode: Auto"), exposure_box);
	QWidget *auto_exp_row = new QWidget(exposure_box);
	QSlider *ev_slider = new QSlider(Qt::Horizontal, auto_exp_row);
	QLabel *ev_readout = new QLabel(auto_exp_row);
	QPushButton *ae_lock_btn = new QPushButton(QStringLiteral("AE Lock"), auto_exp_row);
	QWidget *manual_exp_row = new QWidget(exposure_box);
	QSlider *iso_slider = new QSlider(Qt::Horizontal, manual_exp_row);
	QLabel *iso_readout = new QLabel(manual_exp_row);
	QSlider *shutter_slider = new QSlider(Qt::Horizontal, manual_exp_row);
	QLabel *shutter_readout = new QLabel(manual_exp_row);
	struct ShutterChip { int64_t ns; QPushButton *btn; };
	std::vector<ShutterChip> shutter_chips;

	QWidget *color_box = new QWidget(drawer);
	QComboBox *wb_combo = new QComboBox(color_box);
	QPushButton *awb_lock_btn = new QPushButton(QStringLiteral("AWB Lock"), color_box);
	QWidget *kelvin_row = new QWidget(color_box);
	QSlider *kelvin_slider = new QSlider(Qt::Horizontal, kelvin_row);
	QLabel *kelvin_readout = new QLabel(kelvin_row);
	QWidget *lens_row = new QWidget(color_box);
	QComboBox *lens_combo = new QComboBox(lens_row);
	QWidget *ois_row = new QWidget(color_box);
	QComboBox *ois_combo = new QComboBox(ois_row);
	QWidget *eis_row = new QWidget(color_box);
	QComboBox *eis_combo = new QComboBox(eis_row);
	QWidget *ab_row = new QWidget(color_box);
	QComboBox *ab_combo = new QComboBox(ab_row);
	QPushButton *torch_btn = new QPushButton(QStringLiteral("Torch Off"), color_box);

	ZoomState zoom_state;
	RemoteCapabilities last_caps;
	RemoteControlState last_ctrl;
	std::vector<std::string> cached_wb_modes;
	std::vector<std::string> cached_ab_modes;
	std::vector<RemoteLensOption> cached_lenses;

	void show_zoom(int value)
	{
		zoom_readout->setText(QStringLiteral("%1×").arg(double(value) / zoom_units, 0, 'f', 2));
	}

	void send_cmd(const std::string &cmd, const std::string &val)
	{
		OBSSourceAutoRelease source = obs_get_source_by_uuid(uuid.c_str());
		if (source && !obs_source_removed(source) && std::strcmp(obs_source_get_id(source), camera_source_id) == 0)
			camera_dock_command(source, cmd, val, zoom_state.ssrc, zoom_state.nonce);
	}

public:
	explicit CameraRow(std::string source_uuid, QWidget *parent)
		: QFrame(parent), uuid(std::move(source_uuid))
	{
		setFrameShape(QFrame::StyledPanel);
		auto *layout = new QVBoxLayout(this);
		layout->setContentsMargins(8, 6, 8, 6);
		layout->setSpacing(3);

		auto *header = new QHBoxLayout;
		header->setSpacing(4);
		name->setTextFormat(Qt::PlainText);
		name->setWordWrap(true);
		auto font = name->font();
		font.setBold(true);
		name->setFont(font);
		header->addWidget(name, 1);

		tally->setTextFormat(Qt::PlainText);
		tally->setAlignment(Qt::AlignCenter);
		tally->setContentsMargins(6, 2, 6, 2);
		header->addWidget(tally);

		identify->setAutoDefault(false);
		identify->setToolTip(QStringLiteral("Flash this camera's name on the phone screen"));
		connect(identify, &QPushButton::clicked, this, [this]() {
			OBSSourceAutoRelease source = obs_get_source_by_uuid(uuid.c_str());
			if (source && !obs_source_removed(source) && std::strcmp(obs_source_get_id(source), camera_source_id) == 0)
				camera_dock_identify(source);
		});
		header->addWidget(identify);

		dim_btn->setAutoDefault(false);
		dim_btn->setToolTip(QStringLiteral("Cycle phone screen saver: Normal -> Dim -> Black -> Normal"));
		connect(dim_btn, &QPushButton::clicked, this, [this]() {
			const int next = (last_ctrl.screen_saver + 1) % 3;
			send_cmd("screen_saver", std::to_string(next));
		});
		header->addWidget(dim_btn);

		controls_toggle->setCheckable(true);
		controls_toggle->setAutoDefault(false);
		controls_toggle->setToolTip(QStringLiteral("Show remote focus, exposure, white balance, and lens controls"));
		connect(controls_toggle, &QPushButton::toggled, this, [this](bool checked) {
			drawer->setVisible(checked && last_caps.has_any());
		});
		header->addWidget(controls_toggle);
		layout->addLayout(header);

		for (auto *label : {connection, health, microphone}) {
			label->setTextFormat(Qt::PlainText);
			label->setWordWrap(true);
			layout->addWidget(label);
		}
		health->setVisible(false);

		auto *zoom_layout = new QHBoxLayout;
		auto *zoom_label = new QLabel(QStringLiteral("&Zoom"), this);
		zoom_label->setBuddy(zoom);
		zoom_layout->addWidget(zoom_label);
		zoom_layout->addWidget(zoom, 1);
		zoom_readout->setAlignment(Qt::AlignRight | Qt::AlignVCenter);
		zoom_layout->addWidget(zoom_readout);
		layout->addLayout(zoom_layout);

		zoom->setSingleStep(1);
		zoom->setPageStep(10);
		connect(zoom, &QSlider::valueChanged, this, [this](int value) {
			OBSSourceAutoRelease source = obs_get_source_by_uuid(uuid.c_str());
			if (source && !obs_source_removed(source) && std::strcmp(obs_source_get_id(source), camera_source_id) == 0 &&
			    camera_dock_zoom(source, double(value) / zoom_units, zoom_state))
				show_zoom(value);
		});

		build_drawer();
		drawer->setVisible(false);
		layout->addWidget(drawer);
	}

	void build_drawer()
	{
		auto *d_layout = new QVBoxLayout(drawer);
		d_layout->setContentsMargins(0, 4, 0, 0);
		d_layout->setSpacing(6);

		// Focus box
		auto *f_layout = new QVBoxLayout(focus_box);
		f_layout->setContentsMargins(0, 0, 0, 0);
		f_layout->setSpacing(3);
		auto *f_row = new QHBoxLayout;
		f_row->addWidget(new QLabel(QStringLiteral("Focus"), focus_box));
		af_btn->setAutoDefault(false);
		focus_lock_btn->setCheckable(true);
		focus_lock_btn->setAutoDefault(false);
		f_row->addWidget(af_btn);
		f_row->addWidget(focus_lock_btn);
		focus_readout->setAlignment(Qt::AlignRight | Qt::AlignVCenter);
		f_row->addWidget(focus_readout, 1);
		f_layout->addLayout(f_row);
		focus_slider->setRange(0, 1000);
		f_layout->addWidget(focus_slider);
		connect(af_btn, &QPushButton::clicked, this, [this]() { send_cmd("af_trigger", "1"); });
		connect(focus_lock_btn, &QPushButton::clicked, this, [this](bool checked) {
			send_cmd("focus_lock", checked ? "1" : "0");
		});
		connect(focus_slider, &QSlider::valueChanged, this, [this](int pos) {
			if (last_caps.focus_max <= 0.0f) return;
			const float diopters = last_caps.focus_max * float(pos) / 1000.0f;
			focus_readout->setText(QStringLiteral("%1 D").arg(double(diopters), 0, 'f', 2));
			send_cmd("focus_dist", QString::number(double(diopters), 'f', 2).toStdString());
		});
		d_layout->addWidget(focus_box);

		// Exposure box
		auto *e_layout = new QVBoxLayout(exposure_box);
		e_layout->setContentsMargins(0, 0, 0, 0);
		e_layout->setSpacing(3);
		auto *e_head = new QHBoxLayout;
		e_head->addWidget(new QLabel(QStringLiteral("Exposure"), exposure_box));
		exp_mode_btn->setAutoDefault(false);
		e_head->addWidget(exp_mode_btn, 1);
		e_layout->addLayout(e_head);
		connect(exp_mode_btn, &QPushButton::clicked, this, [this]() {
			send_cmd("exp_mode", last_ctrl.manual_exposure ? "auto" : "manual");
		});

		auto *ae_layout = new QHBoxLayout(auto_exp_row);
		ae_layout->setContentsMargins(0, 0, 0, 0);
		ae_layout->addWidget(new QLabel(QStringLiteral("EV"), auto_exp_row));
		ae_layout->addWidget(ev_slider, 1);
		ev_readout->setAlignment(Qt::AlignRight | Qt::AlignVCenter);
		ae_layout->addWidget(ev_readout);
		ae_lock_btn->setCheckable(true);
		ae_lock_btn->setAutoDefault(false);
		ae_layout->addWidget(ae_lock_btn);
		connect(ev_slider, &QSlider::valueChanged, this, [this](int val) {
			ev_readout->setText(QStringLiteral("%1 EV").arg(double(val) * double(last_caps.ev_step), 0, 'f', 1));
			send_cmd("ev", std::to_string(val));
		});
		connect(ae_lock_btn, &QPushButton::clicked, this, [this](bool checked) {
			send_cmd("ae_lock", checked ? "1" : "0");
		});
		e_layout->addWidget(auto_exp_row);

		auto *me_layout = new QVBoxLayout(manual_exp_row);
		me_layout->setContentsMargins(0, 0, 0, 0);
		me_layout->setSpacing(3);
		auto *iso_row = new QHBoxLayout;
		iso_row->addWidget(new QLabel(QStringLiteral("ISO"), manual_exp_row));
		iso_slider->setRange(0, 1000);
		iso_row->addWidget(iso_slider, 1);
		iso_row->addWidget(iso_readout);
		me_layout->addLayout(iso_row);
		auto *sh_row = new QHBoxLayout;
		sh_row->addWidget(new QLabel(QStringLiteral("Shutter"), manual_exp_row));
		shutter_slider->setRange(0, 1000);
		sh_row->addWidget(shutter_slider, 1);
		sh_row->addWidget(shutter_readout);
		me_layout->addLayout(sh_row);
		auto *chips_row = new QHBoxLayout;
		chips_row->setSpacing(3);
		for (const int64_t stop_ns : {33'333'333LL, 20'000'000LL, 16'666'667LL, 10'000'000LL, 8'333'333LL}) {
			auto *chip = new QPushButton(shutter_text(stop_ns), manual_exp_row);
			chip->setAutoDefault(false);
			chip->setMinimumWidth(40);
			connect(chip, &QPushButton::clicked, this, [this, stop_ns]() {
				send_cmd("shutter_ns", std::to_string(stop_ns));
			});
			chips_row->addWidget(chip);
			shutter_chips.push_back({stop_ns, chip});
		}
		me_layout->addLayout(chips_row);
		connect(iso_slider, &QSlider::valueChanged, this, [this](int pos) {
			if (last_caps.iso_max <= last_caps.iso_min) return;
			const int iso = int(std::llround(pos_to_log(pos, double(last_caps.iso_min), double(last_caps.iso_max))));
			iso_readout->setText(QString::number(iso));
			send_cmd("iso", std::to_string(iso));
		});
		connect(shutter_slider, &QSlider::valueChanged, this, [this](int pos) {
			if (last_caps.time_max_ns <= last_caps.time_min_ns) return;
			const int64_t ns = int64_t(std::llround(pos_to_log(pos, double(last_caps.time_min_ns), double(last_caps.time_max_ns))));
			shutter_readout->setText(shutter_text(ns));
			send_cmd("shutter_ns", std::to_string(ns));
		});
		e_layout->addWidget(manual_exp_row);
		d_layout->addWidget(exposure_box);

		// Color & Optics box
		auto *c_layout = new QVBoxLayout(color_box);
		c_layout->setContentsMargins(0, 0, 0, 0);
		c_layout->setSpacing(3);
		auto *wb_row = new QHBoxLayout;
		wb_row->addWidget(new QLabel(QStringLiteral("WB"), color_box));
		wb_row->addWidget(wb_combo, 1);
		awb_lock_btn->setCheckable(true);
		awb_lock_btn->setAutoDefault(false);
		wb_row->addWidget(awb_lock_btn);
		c_layout->addLayout(wb_row);
		connect(wb_combo, qOverload<int>(&QComboBox::currentIndexChanged), this, [this](int idx) {
			if (idx >= 0) send_cmd("wb_mode", wb_combo->itemData(idx).toString().toStdString());
		});
		connect(awb_lock_btn, &QPushButton::clicked, this, [this](bool checked) {
			send_cmd("awb_lock", checked ? "1" : "0");
		});

		auto *k_layout = new QHBoxLayout(kelvin_row);
		k_layout->setContentsMargins(0, 0, 0, 0);
		k_layout->addWidget(new QLabel(QStringLiteral("Kelvin"), kelvin_row));
		kelvin_slider->setRange(25, 80); // 2500K..8000K in 100K steps
		k_layout->addWidget(kelvin_slider, 1);
		k_layout->addWidget(kelvin_readout);
		connect(kelvin_slider, &QSlider::valueChanged, this, [this](int step) {
			const int k = step * 100;
			kelvin_readout->setText(QStringLiteral("%1K").arg(k));
			send_cmd("wb_kelvin", std::to_string(k));
		});
		c_layout->addWidget(kelvin_row);

		auto add_combo_row = [&](QWidget *row, const QString &label, QComboBox *combo) {
			auto *h = new QHBoxLayout(row);
			h->setContentsMargins(0, 0, 0, 0);
			h->addWidget(new QLabel(label, row));
			h->addWidget(combo, 1);
			c_layout->addWidget(row);
		};
		add_combo_row(lens_row, QStringLiteral("Lens"), lens_combo);
		connect(lens_combo, qOverload<int>(&QComboBox::currentIndexChanged), this, [this](int idx) {
			if (idx >= 0) send_cmd("lens_switch", lens_combo->itemData(idx).toString().toStdString());
		});

		for (QComboBox *cb : {ois_combo, eis_combo}) {
			for (const char *id : {"default", "on", "off"}) cb->addItem(stab_label(id), QString::fromLatin1(id));
		}
		add_combo_row(ois_row, QStringLiteral("OIS"), ois_combo);
		connect(ois_combo, qOverload<int>(&QComboBox::currentIndexChanged), this, [this](int idx) {
			if (idx >= 0) send_cmd("ois", ois_combo->itemData(idx).toString().toStdString());
		});
		add_combo_row(eis_row, QStringLiteral("EIS"), eis_combo);
		connect(eis_combo, qOverload<int>(&QComboBox::currentIndexChanged), this, [this](int idx) {
			if (idx >= 0) send_cmd("eis", eis_combo->itemData(idx).toString().toStdString());
		});
		add_combo_row(ab_row, QStringLiteral("Anti-flicker"), ab_combo);
		connect(ab_combo, qOverload<int>(&QComboBox::currentIndexChanged), this, [this](int idx) {
			if (idx >= 0) send_cmd("antibanding", ab_combo->itemData(idx).toString().toStdString());
		});

		torch_btn->setCheckable(true);
		torch_btn->setAutoDefault(false);
		connect(torch_btn, &QPushButton::clicked, this, [this](bool checked) {
			send_cmd("torch", checked ? "1" : "0");
		});
		c_layout->addWidget(torch_btn);
		d_layout->addWidget(color_box);
	}

	void sync_drawer(const CameraDockStatus &status)
	{
		const auto &caps = status.capabilities;
		const auto &ctrl = status.controls;
		last_caps = caps;
		last_ctrl = ctrl;

		const bool v2 = status.telemetry.v2;
		controls_toggle->setEnabled(v2 && caps.has_any());
		drawer->setVisible(v2 && caps.has_any() && controls_toggle->isChecked());
		if (!drawer->isVisible()) return;

		// Focus
		focus_box->setVisible(caps.has_focus());
		if (caps.has_focus()) {
			af_btn->setVisible(caps.af);
			focus_lock_btn->setVisible(caps.focus_lock);
			{
				const QSignalBlocker b(focus_lock_btn);
				focus_lock_btn->setChecked(ctrl.focus_locked);
				focus_lock_btn->setText(ctrl.focus_locked ? QStringLiteral("Unlock") : QStringLiteral("Lock"));
			}
			const bool has_manual_focus = caps.focus_max > 0.0f;
			focus_slider->setVisible(has_manual_focus);
			focus_readout->setText(ctrl.focus_dist >= 0.0f
				? QStringLiteral("%1 D").arg(double(ctrl.focus_dist), 0, 'f', 2)
				: (ctrl.focus_locked ? QStringLiteral("LOCK") : QStringLiteral("AUTO")));
			if (has_manual_focus && !focus_slider->isSliderDown()) {
				const QSignalBlocker b(focus_slider);
				const float d = ctrl.focus_dist >= 0.0f ? ctrl.focus_dist : 0.0f;
				focus_slider->setValue(std::clamp(int(std::lround(double(d) / double(caps.focus_max) * 1000.0)), 0, 1000));
			}
		}

		// Exposure
		exposure_box->setVisible(caps.has_exposure());
		if (caps.has_exposure()) {
			exp_mode_btn->setVisible(caps.manual_exposure);
			exp_mode_btn->setText(ctrl.manual_exposure ? QStringLiteral("Mode: Manual (tap for Auto)") : QStringLiteral("Mode: Auto (tap for Manual)"));
			const bool show_auto = !ctrl.manual_exposure && (caps.ev_max > caps.ev_min || caps.ae_lock);
			auto_exp_row->setVisible(show_auto);
			if (show_auto) {
				const bool has_ev = caps.ev_max > caps.ev_min;
				ev_slider->setVisible(has_ev);
				ev_readout->setVisible(has_ev);
				if (has_ev && !ev_slider->isSliderDown()) {
					const QSignalBlocker b(ev_slider);
					ev_slider->setRange(caps.ev_min, caps.ev_max);
					ev_slider->setValue(std::clamp(ctrl.ev, caps.ev_min, caps.ev_max));
					ev_readout->setText(QStringLiteral("%1 EV").arg(double(ctrl.ev) * double(caps.ev_step), 0, 'f', 1));
				}
				ae_lock_btn->setVisible(caps.ae_lock);
				{
					const QSignalBlocker b(ae_lock_btn);
					ae_lock_btn->setChecked(ctrl.ae_lock);
					ae_lock_btn->setText(ctrl.ae_lock ? QStringLiteral("AE Locked") : QStringLiteral("AE Lock"));
				}
			}
			const bool show_manual = ctrl.manual_exposure && caps.manual_exposure && caps.iso_max > caps.iso_min && caps.time_max_ns > caps.time_min_ns;
			manual_exp_row->setVisible(show_manual);
			if (show_manual) {
				if (!iso_slider->isSliderDown()) {
					const QSignalBlocker b(iso_slider);
					const int iso = ctrl.iso > 0 ? ctrl.iso : caps.iso_min;
					iso_slider->setValue(log_to_pos(double(iso), double(caps.iso_min), double(caps.iso_max)));
					iso_readout->setText(QString::number(iso));
				}
				if (!shutter_slider->isSliderDown()) {
					const QSignalBlocker b(shutter_slider);
					const int64_t sh = ctrl.shutter_ns > 0 ? ctrl.shutter_ns : caps.time_min_ns;
					shutter_slider->setValue(log_to_pos(double(sh), double(caps.time_min_ns), double(caps.time_max_ns)));
					shutter_readout->setText(shutter_text(sh));
				}
				for (const auto &chip : shutter_chips) {
					chip.btn->setVisible(chip.ns >= caps.time_min_ns && chip.ns <= caps.time_max_ns);
				}
			}
		}

		// Color & Optics
		color_box->setVisible(caps.has_color_optics());
		if (caps.has_color_optics()) {
			const bool has_wb_list = caps.wb_modes.size() > 1;
			wb_combo->setVisible(has_wb_list);
			if (has_wb_list) {
				const QSignalBlocker b(wb_combo);
				if (cached_wb_modes != caps.wb_modes) {
					cached_wb_modes = caps.wb_modes;
					wb_combo->clear();
					for (const auto &id : caps.wb_modes)
						wb_combo->addItem(wb_label(id), QString::fromStdString(id));
				}
				const int idx = wb_combo->findData(QString::fromStdString(ctrl.wb_mode));
				if (idx >= 0) wb_combo->setCurrentIndex(idx);
			}
			awb_lock_btn->setVisible(caps.awb_lock && ctrl.wb_mode == "auto");
			{
				const QSignalBlocker b(awb_lock_btn);
				awb_lock_btn->setChecked(ctrl.awb_lock);
				awb_lock_btn->setText(ctrl.awb_lock ? QStringLiteral("AWB Locked") : QStringLiteral("AWB Lock"));
			}
			const bool show_kelvin = ctrl.wb_mode == "manual";
			kelvin_row->setVisible(show_kelvin);
			if (show_kelvin && !kelvin_slider->isSliderDown()) {
				const QSignalBlocker b(kelvin_slider);
				const int k = std::clamp(ctrl.wb_kelvin, 2500, 8000);
				kelvin_slider->setValue(k / 100);
				kelvin_readout->setText(QStringLiteral("%1K").arg(k));
			}

			const bool has_lenses = caps.lenses.size() > 1;
			lens_row->setVisible(has_lenses);
			if (has_lenses) {
				const QSignalBlocker b(lens_combo);
				bool same = cached_lenses.size() == caps.lenses.size();
				for (size_t i = 0; same && i < caps.lenses.size(); ++i)
					same = cached_lenses[i].key == caps.lenses[i].key && cached_lenses[i].label == caps.lenses[i].label;
				if (!same) {
					cached_lenses = caps.lenses;
					lens_combo->clear();
					for (const auto &l : caps.lenses)
						lens_combo->addItem(QString::fromStdString(l.label), QString::fromStdString(l.key));
				}
				const int idx = lens_combo->findData(QString::fromStdString(ctrl.current_lens_key));
				if (idx >= 0) lens_combo->setCurrentIndex(idx);
			}

			ois_row->setVisible(caps.ois);
			if (caps.ois) {
				const QSignalBlocker b(ois_combo);
				const int idx = ois_combo->findData(QString::fromStdString(ctrl.ois));
				if (idx >= 0) ois_combo->setCurrentIndex(idx);
			}
			eis_row->setVisible(caps.eis);
			if (caps.eis) {
				const QSignalBlocker b(eis_combo);
				const int idx = eis_combo->findData(QString::fromStdString(ctrl.eis));
				if (idx >= 0) eis_combo->setCurrentIndex(idx);
			}
			const bool has_ab = caps.anti_banding_modes.size() > 1;
			ab_row->setVisible(has_ab);
			if (has_ab) {
				const QSignalBlocker b(ab_combo);
				if (cached_ab_modes != caps.anti_banding_modes) {
					cached_ab_modes = caps.anti_banding_modes;
					ab_combo->clear();
					for (const auto &id : caps.anti_banding_modes)
						ab_combo->addItem(ab_label(id), QString::fromStdString(id));
				}
				const int idx = ab_combo->findData(QString::fromStdString(ctrl.anti_banding));
				if (idx >= 0) ab_combo->setCurrentIndex(idx);
			}
			torch_btn->setVisible(caps.torch);
			{
				const QSignalBlocker b(torch_btn);
				torch_btn->setChecked(ctrl.torch);
				torch_btn->setText(ctrl.torch ? QStringLiteral("Torch On") : QStringLiteral("Torch Off"));
			}
		}
	}

	void update_status(const QString &title, const CameraDockStatus &status)
	{
		name->setText(title);
		switch (status.tally) {
		case TallyState::Program:
			tally->setText(QStringLiteral("LIVE"));
			tally->setStyleSheet(QStringLiteral("QLabel { background-color: #d32f2f; color: #ffffff; font-weight: bold; border-radius: 3px; padding: 1px 6px; }"));
			break;
		case TallyState::Preview:
			tally->setText(QStringLiteral("PVW"));
			tally->setStyleSheet(QStringLiteral("QLabel { background-color: #2e7d32; color: #ffffff; font-weight: bold; border-radius: 3px; padding: 1px 6px; }"));
			break;
		default:
			tally->setText(QStringLiteral("IDLE"));
			tally->setStyleSheet(QStringLiteral("QLabel { background-color: #555555; color: #e0e0e0; border-radius: 3px; padding: 1px 6px; }"));
			break;
		}
		identify->setEnabled(status.telemetry.v2);
		identify->setAccessibleName(QStringLiteral("Identify %1").arg(title));
		dim_btn->setEnabled(status.telemetry.v2);
		dim_btn->setText(status.controls.screen_saver == 2 ? QStringLiteral("Black")
			: status.controls.screen_saver == 1 ? QStringLiteral("Dimmed")
			: QStringLiteral("Dim"));

		connection->setText(QString::fromStdString(status.connection));
		const auto health_text = status.telemetry.describe();
		health->setVisible(!health_text.empty());
		if (!health_text.empty()) {
			health->setText(QString::fromStdString(health_text));
			const bool critical = status.telemetry.thermal >= 3 ||
				(status.telemetry.battery_pct >= 0 && status.telemetry.battery_pct <= 10);
			const bool warn = status.telemetry.thermal == 2 ||
				(status.telemetry.battery_pct >= 0 && status.telemetry.battery_pct <= 20);
			if (critical)
				health->setStyleSheet(QStringLiteral("QLabel { color: #ff5252; font-weight: bold; }"));
			else if (warn)
				health->setStyleSheet(QStringLiteral("QLabel { color: #ffb300; font-weight: bold; }"));
			else
				health->setStyleSheet(QString());
		}

		microphone->setText(QString::fromStdString(status.microphone));
		zoom->setAccessibleName(QStringLiteral("Camera zoom for %1").arg(title));
		const auto &state = status.zoom;
		const bool same_session = zoom_state.nonce == state.nonce && zoom_state.ssrc == state.ssrc;
		zoom_state = state;
		{
			const QSignalBlocker block(zoom);
			const bool valid_range = state.available() && double(state.maximum) * zoom_units < std::numeric_limits<int>::max();
			const int minimum = valid_range ? int(std::ceil(double(state.minimum) * zoom_units - 0.0001)) : 0;
			const int maximum = valid_range ? int(std::floor(double(state.maximum) * zoom_units + 0.0001)) : 0;
			const bool enabled = valid_range && maximum > minimum;
			zoom->setEnabled(enabled);
			const auto help = QString::fromStdString(state.describe());
			zoom->setToolTip(help);
			zoom_readout->setToolTip(help);
			if (!enabled) {
				zoom_readout->setText(QStringLiteral("—"));
				zoom->setSliderDown(false);
			} else {
				const bool same_range = zoom->minimum() == minimum && zoom->maximum() == maximum;
				if (!same_session || !same_range)
					zoom->setSliderDown(false);
				zoom->setRange(minimum, maximum);
				if (!zoom->isSliderDown()) {
					const double value = std::clamp(status.zoom_value * zoom_units, double(minimum), double(maximum));
					zoom->setValue(int(std::lround(value)));
					show_zoom(zoom->value());
				}
			}
		}

		sync_drawer(status);
	}
};

class CameraDock final : public QScrollArea {
	QWidget *content = new QWidget;
	QVBoxLayout *rows_layout = new QVBoxLayout(content);
	QLabel *empty = new QLabel(QStringLiteral("Add a CamSure Camera source in OBS."), content);
	QTimer timer;
	std::map<std::string, CameraRow *> rows;

	void refresh()
	{
		std::vector<OBSSource> sources;
		obs_enum_sources([](void *context, obs_source_t *source) {
			if (std::strcmp(obs_source_get_id(source), camera_source_id) == 0 && !obs_source_removed(source))
				static_cast<std::vector<OBSSource> *>(context)->emplace_back(source);
			return true;
		}, &sources);
		// Only hold OBS references for this refresh. Rows keep only the UUID.
		struct Entry {
			std::string uuid;
			QString name;
			CameraDockStatus status;
		};
		std::vector<Entry> entries;
		entries.reserve(sources.size());
		for (const auto &source : sources) {
			if (source && !obs_source_removed(source)) {
				auto status = camera_dock_status(source);
				if (!status.connection.empty())
					entries.push_back({obs_source_get_uuid(source), QString::fromUtf8(obs_source_get_name(source)), std::move(status)});
			}
		}
		std::sort(entries.begin(), entries.end(), [](const Entry &a, const Entry &b) {
			const int order = QString::localeAwareCompare(a.name, b.name);
			return order == 0 ? a.uuid < b.uuid : order < 0;
		});
		for (auto row = rows.begin(); row != rows.end();) {
			if (std::none_of(entries.begin(), entries.end(), [&](const Entry &entry) { return entry.uuid == row->first; })) {
				delete row->second;
				row = rows.erase(row);
			} else {
				++row;
			}
		}
		int position = 0;
		for (const auto &entry : entries) {
			auto [it, inserted] = rows.try_emplace(entry.uuid, nullptr);
			if (inserted)
				it->second = new CameraRow(entry.uuid, content);
			auto *row = it->second;
			if (rows_layout->indexOf(row) != position) {
				rows_layout->removeWidget(row);
				rows_layout->insertWidget(position, row);
			}
			row->update_status(entry.name, entry.status);
			++position;
		}
		empty->setVisible(entries.empty());
	}

protected:
	void showEvent(QShowEvent *event) override
	{
		QScrollArea::showEvent(event);
		refresh();
		timer.start();
	}

	void hideEvent(QHideEvent *event) override
	{
		timer.stop();
		QScrollArea::hideEvent(event);
	}

public:
	CameraDock()
	{
		setWidgetResizable(true);
		setFrameShape(QFrame::NoFrame);
		setWidget(content);
		empty->setWordWrap(true);
		rows_layout->addWidget(empty);
		rows_layout->addStretch();
		timer.setInterval(500);
		connect(&timer, &QTimer::timeout, this, &CameraDock::refresh);
	}
};

void frontend_event(obs_frontend_event event, void *)
{
	if (event == OBS_FRONTEND_EVENT_EXIT)
		unregister_camera_dock();
}
}

void register_camera_dock()
{
	if (dock_registered || !qobject_cast<QApplication *>(QCoreApplication::instance()) || !obs_frontend_get_main_window())
		return;
	auto *dock = new CameraDock;
	dock_registered = obs_frontend_add_dock_by_id(dock_id, "CamSure", dock);
	if (dock_registered) {
		obs_frontend_add_event_callback(frontend_event, nullptr);
		blog(LOG_INFO, "[CamSure] Registered CamSure in the OBS Docks menu");
	} else {
		delete dock;
		blog(LOG_WARNING, "[CamSure] Could not register the OBS dock");
	}
}

void unregister_camera_dock()
{
	if (!dock_registered)
		return;
	dock_registered = false;
	obs_frontend_remove_event_callback(frontend_event, nullptr);
	obs_frontend_remove_dock(dock_id);
}
}
