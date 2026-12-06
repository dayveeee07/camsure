// SPDX-License-Identifier: GPL-2.0-or-later
#include "camera-dock.hpp"
#include "camera-dock-model.hpp"

#include <obs-frontend-api.h>
#include <obs.hpp>

#include <QAbstractItemView>
#include <QApplication>
#include <QComboBox>
#include <QDockWidget>
#include <QFrame>
#include <QHBoxLayout>
#include <QHideEvent>
#include <QInputDialog>
#include <QLabel>
#include <QMenu>
#include <QPointer>
#include <QPushButton>
#include <QScrollArea>
#include <QSettings>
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
#include <mutex>
#include <set>
#include <utility>
#include <vector>

namespace camsure {
namespace {
constexpr char dock_id[] = "camsure-cameras";
constexpr int zoom_units = 100;
bool dock_registered = false;
QPointer<QAction> open_cues_action;
QTimer *preview_timer = nullptr;
std::mutex preview_mutex;
using PreviewCameras = std::set<std::string, std::less<>>;
PreviewCameras preview_cameras;

void refresh_preview_tally()
{
	OBSSourceAutoRelease preview = obs_frontend_get_current_preview_scene();
	PreviewCameras cameras;
	if (preview) {
		obs_source_enum_active_tree(preview, [](obs_source_t *, obs_source_t *source, void *data) {
			if (std::strcmp(obs_source_get_id(source), camera_source_id) == 0) {
				if (const char *uuid = obs_source_get_uuid(source))
					static_cast<PreviewCameras *>(data)->emplace(uuid);
			}
		}, &cameras);
	}
	std::lock_guard<std::mutex> lock(preview_mutex);
	preview_cameras.swap(cameras);
}

QStringList shot_presets()
{
	QSettings settings(QStringLiteral("CamSure"), QStringLiteral("OBS Camera Dock"));
	const QStringList defaults = {QStringLiteral("Go wide"), QStringLiteral("Go tighter"), QStringLiteral("Pulpit · tight"),
		QStringLiteral("Choir · wide")};
	return settings.value(QStringLiteral("shotPresets"), defaults).toStringList();
}

QString cue_mode_label(CueMode mode)
{
	if (mode == CueMode::MoveNow) return QStringLiteral("Move now");
	if (mode == CueMode::NextShot) return QStringLiteral("Next shot");
	return QStringLiteral("Crew cue");
}

QString crew_reply_label(const std::string &reply)
{
	if (reply == "ready") return QStringLiteral("Ready");
	if (reply == "moment") return QStringLiteral("Need a moment");
	if (reply == "cant") return QStringLiteral("Can’t get shot");
	if (reply == "help") return QStringLiteral("Need help");
	return {};
}

struct ReplyPillStyle {
	QString label;
	const char *bg = nullptr;
	const char *hover = nullptr;
	const char *border = nullptr;
	const char *pulse_border = nullptr;
	const char *text = nullptr;
	const char *row_accent = nullptr;
	bool urgent = false;
};

ReplyPillStyle reply_pill_style(const std::string &reply)
{
	if (reply == "ready")
		return {QStringLiteral("✓ READY   ×"), "#0f766e", "#115e59", "#2dd4bf", "#ccfbf1", "#ffffff", nullptr, false};
	if (reply == "moment")
		return {QStringLiteral("● NEED A MOMENT   ×"), "#f59e0b", "#d97706", "#fde68a", "#ffffff", "#111827", nullptr, false};
	if (reply == "cant")
		return {QStringLiteral("✕ CAN’T GET SHOT   ×"), "#ea580c", "#c2410c", "#fdba74", "#ffffff", "#ffffff", "#ea580c", true};
	if (reply == "help")
		return {QStringLiteral("▲ NEED HELP   ×"), "#be185d", "#9d174d", "#f9a8d4", "#ffffff", "#ffffff", "#ec4899", true};
	return {};
}

bool telemetry_has_warning(const PhoneTelemetry &telemetry)
{
	return telemetry.thermal >= 2 || (telemetry.battery_pct >= 0 && telemetry.battery_pct <= 20);
}

bool status_has_urgent_reply(const CameraDockStatus &status)
{
	const bool matches = (status.crew.reply_to == 0 || status.crew.reply_to == status.crew.outgoing.id) &&
		status.zoom.nonce != 0 && !crew_reply_label(status.crew.reply).isEmpty();
	return matches && (status.crew.reply == "cant" || status.crew.reply == "help");
}

QString chip_style(const char *bg, const char *border, const char *fg = nullptr)
{
	if (fg) {
		return QStringLiteral(
			"QLabel { background-color: %1; border: 1px solid %2; color: %3; "
			"border-radius: 8px; padding: 1px 6px; font-size: 10px; font-weight: bold; }")
			.arg(QString::fromLatin1(bg), QString::fromLatin1(border), QString::fromLatin1(fg));
	}
	return QStringLiteral(
		"QLabel { background-color: %1; border: 1px solid %2; "
		"border-radius: 8px; padding: 1px 6px; font-size: 10px; }")
		.arg(QString::fromLatin1(bg), QString::fromLatin1(border));
}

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

QString row_frame_style(const char *accent_hex, int border_px = 3)
{
	return QStringLiteral(
		"QFrame#camsureCameraRow { border: 1px solid rgba(128, 128, 128, 0.28); "
		"border-left: %2px solid %1; border-radius: 6px; background-color: rgba(128, 128, 128, 0.06); } "
		"QWidget#camsureSubCard { border: 1px solid rgba(128, 128, 128, 0.22); "
		"border-radius: 5px; background-color: rgba(128, 128, 128, 0.07); } "
		"QFrame#camsureCameraRow QPushButton { padding: 3px 7px; border-radius: 4px; "
		"border: 1px solid rgba(128, 128, 128, 0.30); } "
		"QFrame#camsureCameraRow QPushButton:checked { border: 1px solid #d99b1e; "
		"background-color: rgba(217, 155, 30, 0.22); }").arg(QString::fromLatin1(accent_hex)).arg(border_px);
}

OBSSource find_camera_source(const std::string &uuid)
{
	OBSSourceAutoRelease source = obs_get_source_by_uuid(uuid.c_str());
	if (source && !obs_source_removed(source) && std::strcmp(obs_source_get_id(source), camera_source_id) == 0)
		return OBSSource(source.Get());
	return {};
}

class CameraRow final : public QFrame {
	std::string uuid;
	QLabel *name = new QLabel(this);
	QLabel *source_sublabel = new QLabel(this);
	QPushButton *role_btn = new QPushButton(QStringLiteral("Role"), this);
	QLabel *tally = new QLabel(this);
	QPushButton *controls_toggle = new QPushButton(QStringLiteral("Controls"), this);

	QLabel *transport_chip = new QLabel(this);
	QLabel *stream_chip = new QLabel(this);
	QLabel *lens_chip = new QLabel(this);
	QLabel *battery_chip = new QLabel(this);
	QLabel *thermal_chip = new QLabel(this);
	QLabel *drops_chip = new QLabel(this);

	QPushButton *mic_toggle = new QPushButton(QStringLiteral("Mic Off"), this);
	QComboBox *latency_combo = new QComboBox(this);
	QPushButton *identify = new QPushButton(QStringLiteral("Identify"), this);
	QPushButton *dim_btn = new QPushButton(QStringLiteral("Dim"), this);
	QPushButton *cue_button = new QPushButton(QStringLiteral("Send cue"), this);
	QMenu *cue_menu = new QMenu(cue_button);
	QPushButton *rx_toggle = new QPushButton(QStringLiteral("Stop"), this);

	QLabel *cue_status = new QLabel(this);
	QPushButton *reply_pill = new QPushButton(this);
	QTimer reply_pulse_timer{this};
	struct ReplyKey {
		uint64_t nonce = 0;
		uint32_t reply_to = 0;
		std::string reply;
		bool empty() const { return reply.empty(); }
		bool operator==(const ReplyKey &other) const
		{
			return nonce == other.nonce && reply_to == other.reply_to && reply == other.reply;
		}
		bool operator!=(const ReplyKey &other) const { return !(*this == other); }
	};
	ReplyKey last_reply_key;
	ReplyKey ack_reply_key;
	std::string active_reply_wire;
	int reply_pulse_ticks = 0;
	bool reply_pulse_bright = false;
	QLabel *cue_error = new QLabel(this);
	CrewStatus crew;

	QLabel *connection = new QLabel(this);
	QLabel *microphone = new QLabel(this);
	QWidget *zoom_row_widget = new QWidget(this);
	QSlider *zoom = new QSlider(Qt::Horizontal, zoom_row_widget);
	QLabel *zoom_readout = new QLabel(zoom_row_widget);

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
	std::string last_obs_name;
	std::string last_role_name;
	bool last_v2 = false;
	bool last_video_live = false;
	bool last_rx_running = false;
	bool compact_mode = false;
	std::vector<std::string> cached_wb_modes;
	std::vector<std::string> cached_ab_modes;
	std::vector<RemoteLensOption> cached_lenses;
	std::string tally_accent = "#5a6270";
	std::string last_row_accent;
	int last_row_border = 3;

	void sync_row_style(const char *accent_hex, int border_px)
	{
		if (last_row_accent == accent_hex && last_row_border == border_px) return;
		last_row_accent = accent_hex;
		last_row_border = border_px;
		setStyleSheet(row_frame_style(accent_hex, border_px));
	}

	void show_zoom(int value)
	{
		zoom_readout->setText(QStringLiteral("%1×").arg(double(value) / zoom_units, 0, 'f', 2));
	}

	void send_cmd(const std::string &cmd, const std::string &val)
	{
		if (OBSSource source = find_camera_source(uuid))
			camera_dock_command(source, cmd, val, zoom_state.ssrc, zoom_state.nonce);
	}

	void send_cue(CueMode mode, const QString &text, const ZoomState &expected)
	{
		OBSSource source = find_camera_source(uuid);
		const bool sent = source && camera_dock_cue(source, mode, text.toStdString(), expected) != 0;
		if (sent) ack_reply_key = {};
		cue_error->setText(sent ? QString() : QStringLiteral("Cue unavailable. Check the camera connection and cue text."));
		cue_error->setVisible(!sent);
	}

	void open_role_editor()
	{
		auto *editor = new QInputDialog(this);
		editor->setAttribute(Qt::WA_DeleteOnClose);
		editor->setWindowTitle(QStringLiteral("Camera role · %1").arg(QString::fromStdString(last_obs_name)));
		editor->setLabelText(QStringLiteral("Optional live role label (leave blank to auto-use OBS source name):"));
		editor->setTextValue(QString::fromStdString(last_role_name));
		editor->setOkButtonText(QStringLiteral("Save"));
		connect(editor, &QInputDialog::textValueSelected, this, [this](const QString &text) {
			if (OBSSource source = find_camera_source(uuid))
				camera_dock_set_role_name(source, text.toStdString());
		});
		editor->open();
	}

	void open_cue_editor(CueMode mode, const ZoomState &expected)
	{
		auto *editor = new QInputDialog(this);
		editor->setAttribute(Qt::WA_DeleteOnClose);
		editor->setWindowTitle(QStringLiteral("%1 · %2").arg(name->text(), cue_mode_label(mode)));
		editor->setLabelText(QStringLiteral("Shot or instruction"));
		editor->setOkButtonText(QStringLiteral("Send"));
		connect(editor, &QInputDialog::textValueSelected, this, [this, mode, expected](const QString &text) {
			send_cue(mode, text.simplified(), expected);
		});
		editor->open();
	}

	void edit_presets()
	{
		auto *editor = new QInputDialog(this);
		editor->setAttribute(Qt::WA_DeleteOnClose);
		editor->setWindowTitle(QStringLiteral("CamSure shot presets"));
		editor->setLabelText(QStringLiteral("Enter one preset per line, up to 16."));
		editor->setOption(QInputDialog::UsePlainTextEditForTextInput);
		editor->setTextValue(shot_presets().join(QLatin1Char('\n')));
		connect(editor, &QInputDialog::textValueSelected, this, [](const QString &text) {
			QStringList presets;
			for (const auto &line : text.split(QLatin1Char('\n'))) {
				const auto preset = line.simplified().left(64);
				if (!preset.isEmpty() && !presets.contains(preset)) presets.append(preset);
				if (presets.size() == 16) break;
			}
			QSettings settings(QStringLiteral("CamSure"), QStringLiteral("OBS Camera Dock"));
			settings.setValue(QStringLiteral("shotPresets"), presets);
		});
		editor->open();
	}

	void populate_cues()
	{
		cue_menu->clear();
		const auto expected = zoom_state;
		const auto presets = shot_presets();
		for (const auto &instruction : {QStringLiteral("Stand by"), QStringLiteral("Hold shot")}) {
			auto *action = cue_menu->addAction(instruction, this, [this, instruction, expected]() {
				send_cue(CueMode::Instruction, instruction, expected);
			});
			action->setEnabled(crew.supported);
		}
		cue_menu->addSeparator();
		for (const auto mode : {CueMode::NextShot, CueMode::MoveNow}) {
			auto *group = cue_menu->addMenu(cue_mode_label(mode));
			group->setEnabled(crew.supported);
			for (const auto &preset : presets) {
				QString menu_label = preset;
				menu_label.replace(QLatin1Char('&'), QStringLiteral("&&"));
				group->addAction(menu_label, this, [this, mode, preset, expected]() { send_cue(mode, preset, expected); });
			}
			group->addAction(QStringLiteral("Custom cue…"), this, [this, mode, expected]() { open_cue_editor(mode, expected); });
		}
		auto *clear = cue_menu->addAction(QStringLiteral("Clear cue"), this, [this, expected]() {
			send_cue(CueMode::Clear, {}, expected);
		});
		clear->setEnabled(crew.supported && crew.outgoing.id != 0);
		cue_menu->addSeparator();
		cue_menu->addAction(QStringLiteral("Edit shot presets…"), this, [this]() { edit_presets(); });
	}

	void apply_reply_visuals()
	{
		if (active_reply_wire.empty()) {
			reply_pill->hide();
			sync_row_style(tally_accent.c_str(), 3);
			return;
		}
		const auto style = reply_pill_style(active_reply_wire);
		if (!style.bg) {
			reply_pill->hide();
			sync_row_style(tally_accent.c_str(), 3);
			return;
		}
		reply_pill->setText(style.label);
		reply_pill->setAccessibleName(
			QStringLiteral("Camera reply: %1. Click to acknowledge.").arg(crew_reply_label(active_reply_wire)));
		reply_pill->setStyleSheet(QStringLiteral(
			"QPushButton#camsureReplyPill {"
			" background-color: %1; color: %2; font-weight: bold;"
			" border: 2px solid %3; border-radius: 11px; padding: 3px 10px;"
			" }"
			"QPushButton#camsureReplyPill:hover { background-color: %4; }")
			.arg(QString::fromLatin1(style.bg), QString::fromLatin1(style.text),
				QString::fromLatin1(reply_pulse_bright ? style.pulse_border : style.border),
				QString::fromLatin1(style.hover)));
		reply_pill->show();
		if (style.urgent && style.row_accent)
			sync_row_style(style.row_accent, 4);
		else
			sync_row_style(tally_accent.c_str(), 3);
	}

	void update_cue_status()
	{
		QString text;
		if (crew.outgoing.id) {
			text = QStringLiteral("%1 · %2 · %3").arg(
				cue_mode_label(crew.outgoing.mode),
				QString::fromStdString(crew.outgoing.text),
				crew.seen == crew.outgoing.id ? QStringLiteral("Seen") : QStringLiteral("Sending…"));
		}
		cue_status->setText(text);
		cue_status->setVisible(!text.isEmpty());

		const bool reply_matches = (crew.reply_to == 0 || crew.reply_to == crew.outgoing.id) &&
			!crew_reply_label(crew.reply).isEmpty() && zoom_state.nonce != 0;
		if (!reply_matches) {
			last_reply_key = {};
			ack_reply_key = {};
			active_reply_wire.clear();
			reply_pulse_timer.stop();
			reply_pulse_ticks = 0;
			reply_pulse_bright = false;
			apply_reply_visuals();
			return;
		}
		const ReplyKey current{zoom_state.nonce, crew.reply_to, crew.reply};
		if (current != last_reply_key) {
			last_reply_key = current;
			if (current != ack_reply_key) {
				reply_pulse_ticks = 10;
				reply_pulse_bright = true;
				reply_pulse_timer.start(300);
			}
		}
		if (current == ack_reply_key) {
			active_reply_wire.clear();
			reply_pulse_timer.stop();
			reply_pulse_ticks = 0;
			reply_pulse_bright = false;
		} else {
			active_reply_wire = crew.reply;
		}
		apply_reply_visuals();
	}

	void apply_compact_visibility()
	{
		zoom_row_widget->setVisible(!compact_mode);
		microphone->setVisible(!compact_mode);
		connection->setVisible(!compact_mode || !last_video_live);
	}

	void update_parameter_chips(const CameraDockStatus &status)
	{
		const auto default_chip_bg = "rgba(128, 128, 128, 0.14)";
		const auto default_chip_border = "rgba(128, 128, 128, 0.30)";

		const bool has_transport = !status.transport.empty();
		transport_chip->setVisible(has_transport);
		if (has_transport) {
			transport_chip->setText(QString::fromStdString(status.transport));
			transport_chip->setStyleSheet(chip_style(default_chip_bg, default_chip_border));
		}

		QStringList stream_parts;
		const std::string res = format_resolution_tag(status.video_width, status.video_height);
		if (!res.empty()) stream_parts << QString::fromStdString(res);
		if (status.telemetry.v2 && status.telemetry.fps > 0.0f)
			stream_parts << QStringLiteral("%1 fps").arg(double(status.telemetry.fps), 0, 'f', 1);
		const std::string kbps = format_bitrate_tag(status.telemetry.bitrate_kbps);
		if (!kbps.empty()) stream_parts << QString::fromStdString(kbps);
		if (!status.decoder_backend.empty())
			stream_parts << QString::fromStdString(status.decoder_backend);
		const bool has_stream = !stream_parts.isEmpty();
		stream_chip->setVisible(has_stream);
		if (has_stream) {
			stream_chip->setText(stream_parts.join(QStringLiteral(" · ")));
			stream_chip->setStyleSheet(chip_style(default_chip_bg, default_chip_border));
		}

		const bool has_lens = status.telemetry.v2 && !status.telemetry.lens.empty();
		lens_chip->setVisible(has_lens);
		if (has_lens) {
			lens_chip->setText(QString::fromStdString(status.telemetry.lens));
			lens_chip->setStyleSheet(chip_style(default_chip_bg, default_chip_border));
		}

		const bool has_battery = status.telemetry.v2 && status.telemetry.battery_pct >= 0;
		battery_chip->setVisible(has_battery);
		if (has_battery) {
			QString bat = QStringLiteral("Bat %1%").arg(status.telemetry.battery_pct);
			if (status.telemetry.charging) bat += QStringLiteral("⚡");
			battery_chip->setText(bat);
			if (status.telemetry.battery_pct <= 10)
				battery_chip->setStyleSheet(chip_style("#991b1b", "#f87171", "#ffffff"));
			else if (status.telemetry.battery_pct <= 20)
				battery_chip->setStyleSheet(chip_style("#b45309", "#fbbf24", "#ffffff"));
			else
				battery_chip->setStyleSheet(chip_style(default_chip_bg, default_chip_border));
		}

		const char *therm = nullptr;
		switch (status.telemetry.thermal) {
		case 0: therm = "OK"; break;
		case 1: therm = "Warm-light"; break;
		case 2: therm = "Warm"; break;
		case 3: therm = "Hot"; break;
		case 4: therm = "Critical"; break;
		default: break;
		}
		const bool has_thermal = status.telemetry.v2 && (therm != nullptr || status.telemetry.temp_c > 0.0f);
		thermal_chip->setVisible(has_thermal);
		if (has_thermal) {
			QString text = therm ? QString::fromLatin1(therm) : QStringLiteral("Temp");
			if (status.telemetry.temp_c > 0.0f)
				text += QStringLiteral(" %1°C").arg(double(status.telemetry.temp_c), 0, 'f', 1);
			thermal_chip->setText(text);
			if (status.telemetry.thermal >= 3)
				thermal_chip->setStyleSheet(chip_style("#991b1b", "#f87171", "#ffffff"));
			else if (status.telemetry.thermal == 2)
				thermal_chip->setStyleSheet(chip_style("#b45309", "#fbbf24", "#ffffff"));
			else
				thermal_chip->setStyleSheet(chip_style(default_chip_bg, default_chip_border));
		}

		const bool has_drops = status.telemetry.v2 && status.telemetry.packet_gaps > 0;
		drops_chip->setVisible(has_drops);
		if (has_drops) {
			drops_chip->setText(QStringLiteral("%1 drops").arg(status.telemetry.packet_gaps));
			drops_chip->setStyleSheet(chip_style("#78350f", "#f59e0b", "#fef3c7"));
		}
	}

public:
	explicit CameraRow(std::string source_uuid, QWidget *parent)
		: QFrame(parent), uuid(std::move(source_uuid))
	{
		setFrameShape(QFrame::StyledPanel);
		setObjectName(QStringLiteral("camsureCameraRow"));
		sync_row_style("#5a6270", 3);
		auto *layout = new QVBoxLayout(this);
		layout->setContentsMargins(10, 8, 10, 8);
		layout->setSpacing(4);

		// Header: Role/Display Name + optional OBS source sublabel + Role button + Tally + Controls
		auto *header = new QHBoxLayout;
		header->setSpacing(4);
		auto *title_col = new QVBoxLayout;
		title_col->setSpacing(0);
		name->setTextFormat(Qt::PlainText);
		name->setWordWrap(true);
		auto font = name->font();
		font.setBold(true);
		name->setFont(font);
		title_col->addWidget(name);

		source_sublabel->setTextFormat(Qt::PlainText);
		auto sub_font = source_sublabel->font();
		if (sub_font.pointSize() > 9) sub_font.setPointSize(sub_font.pointSize() - 2);
		source_sublabel->setFont(sub_font);
		source_sublabel->setStyleSheet(QStringLiteral("QLabel { color: rgba(160, 168, 180, 0.9); }"));
		source_sublabel->hide();
		title_col->addWidget(source_sublabel);
		header->addLayout(title_col, 1);

		role_btn->setAutoDefault(false);
		role_btn->setToolTip(QStringLiteral("Set optional camera role name (leave blank to auto-use OBS source name)"));
		connect(role_btn, &QPushButton::clicked, this, [this]() { open_role_editor(); });
		header->addWidget(role_btn);

		tally->setTextFormat(Qt::PlainText);
		tally->setAlignment(Qt::AlignCenter);
		tally->setContentsMargins(6, 2, 6, 2);
		header->addWidget(tally);

		controls_toggle->setCheckable(true);
		controls_toggle->setAutoDefault(false);
		controls_toggle->setToolTip(QStringLiteral("Show remote focus, exposure, white balance, and lens controls"));
		connect(controls_toggle, &QPushButton::toggled, this, [this](bool checked) {
			drawer->setVisible(checked && last_caps.has_any());
		});
		header->addWidget(controls_toggle);
		layout->addLayout(header);

		// Live parameter chip rows (visible in both Compact and Full modes)
		auto *chip_row_1 = new QHBoxLayout;
		chip_row_1->setSpacing(4);
		for (auto *chip : {transport_chip, stream_chip, lens_chip}) {
			chip->setTextFormat(Qt::PlainText);
			chip->hide();
			chip_row_1->addWidget(chip);
		}
		chip_row_1->addStretch(1);
		layout->addLayout(chip_row_1);

		auto *chip_row_2 = new QHBoxLayout;
		chip_row_2->setSpacing(4);
		for (auto *chip : {battery_chip, thermal_chip, drops_chip}) {
			chip->setTextFormat(Qt::PlainText);
			chip->hide();
			chip_row_2->addWidget(chip);
		}
		chip_row_2->addStretch(1);
		layout->addLayout(chip_row_2);

		// Quick OBS Parameter & Action Row
		auto *quick_row = new QHBoxLayout;
		quick_row->setSpacing(4);
		mic_toggle->setCheckable(true);
		mic_toggle->setAutoDefault(false);
		mic_toggle->setToolTip(QStringLiteral("Hot-toggle phone microphone reception in OBS"));
		connect(mic_toggle, &QPushButton::clicked, this, [this](bool checked) {
			if (OBSSource source = find_camera_source(uuid))
				camera_dock_set_audio_enabled(source, checked);
		});
		quick_row->addWidget(mic_toggle);

		latency_combo->addItem(QStringLiteral("Ultra-Low"), QStringLiteral("ultra-low"));
		latency_combo->addItem(QStringLiteral("Balanced"), QStringLiteral("balanced"));
		latency_combo->addItem(QStringLiteral("Stable"), QStringLiteral("stable"));
		connect(latency_combo, qOverload<int>(&QComboBox::currentIndexChanged), this, [this](int idx) {
			if (idx < 0) return;
			if (OBSSource source = find_camera_source(uuid))
				camera_dock_set_latency_profile(source, latency_combo->itemData(idx).toString().toStdString());
		});
		quick_row->addWidget(latency_combo);

		identify->setAutoDefault(false);
		identify->setToolTip(QStringLiteral("Flash this camera's name on the phone screen"));
		connect(identify, &QPushButton::clicked, this, [this]() { trigger_identify(); });
		quick_row->addWidget(identify);

		dim_btn->setAutoDefault(false);
		dim_btn->setToolTip(QStringLiteral("Cycle phone screen saver: Normal -> Dim -> Black -> Normal"));
		connect(dim_btn, &QPushButton::clicked, this, [this]() {
			const int next = (last_ctrl.screen_saver + 1) % 3;
			send_cmd("screen_saver", std::to_string(next));
		});
		quick_row->addWidget(dim_btn);

		cue_button->setAutoDefault(false);
		cue_button->setMenu(cue_menu);
		connect(cue_menu, &QMenu::aboutToShow, this, [this]() { populate_cues(); });
		quick_row->addWidget(cue_button);

		rx_toggle->setAutoDefault(false);
		rx_toggle->setToolTip(QStringLiteral("Start or stop this camera's managed receiver"));
		connect(rx_toggle, &QPushButton::clicked, this, [this]() {
			if (OBSSource source = find_camera_source(uuid))
				camera_dock_set_receiver_running(source, !last_rx_running);
		});
		quick_row->addWidget(rx_toggle);
		quick_row->addStretch(1);
		layout->addLayout(quick_row);

		cue_status->setTextFormat(Qt::PlainText);
		cue_status->setWordWrap(true);
		cue_status->hide();
		layout->addWidget(cue_status);

		reply_pill->setObjectName(QStringLiteral("camsureReplyPill"));
		reply_pill->setAutoDefault(false);
		reply_pill->setFlat(true);
		reply_pill->setCursor(Qt::PointingHandCursor);
		reply_pill->setToolTip(QStringLiteral("Camera reply — click to acknowledge"));
		reply_pill->hide();
		connect(reply_pill, &QPushButton::clicked, this, [this]() {
			if (!last_reply_key.empty())
				ack_reply_key = last_reply_key;
			active_reply_wire.clear();
			reply_pulse_timer.stop();
			reply_pulse_ticks = 0;
			reply_pulse_bright = false;
			apply_reply_visuals();
		});
		connect(&reply_pulse_timer, &QTimer::timeout, this, [this]() {
			if (reply_pulse_ticks <= 1 || active_reply_wire.empty()) {
				reply_pulse_timer.stop();
				reply_pulse_ticks = 0;
				reply_pulse_bright = false;
			} else {
				--reply_pulse_ticks;
				reply_pulse_bright = !reply_pulse_bright;
			}
			apply_reply_visuals();
		});
		auto *reply_row = new QHBoxLayout;
		reply_row->setContentsMargins(0, 2, 0, 2);
		reply_row->addWidget(reply_pill, 0, Qt::AlignLeft);
		reply_row->addStretch(1);
		layout->addLayout(reply_row);

		cue_error->setTextFormat(Qt::PlainText);
		cue_error->setWordWrap(true);
		cue_error->hide();
		layout->addWidget(cue_error);

		for (auto *label : {connection, microphone}) {
			label->setTextFormat(Qt::PlainText);
			label->setWordWrap(true);
			auto small_font = label->font();
			if (small_font.pointSize() > 9) small_font.setPointSize(small_font.pointSize() - 1);
			label->setFont(small_font);
			layout->addWidget(label);
		}

		auto *zoom_layout = new QHBoxLayout(zoom_row_widget);
		zoom_layout->setContentsMargins(0, 0, 0, 0);
		auto *zoom_label = new QLabel(QStringLiteral("&Zoom"), zoom_row_widget);
		zoom_label->setBuddy(zoom);
		zoom_layout->addWidget(zoom_label);
		zoom_layout->addWidget(zoom, 1);
		zoom_readout->setAlignment(Qt::AlignRight | Qt::AlignVCenter);
		zoom_layout->addWidget(zoom_readout);
		layout->addWidget(zoom_row_widget);

		zoom->setSingleStep(1);
		zoom->setPageStep(10);
		connect(zoom, &QSlider::valueChanged, this, [this](int value) {
			if (OBSSource source = find_camera_source(uuid)) {
				if (camera_dock_zoom(source, double(value) / zoom_units, zoom_state))
					show_zoom(value);
			}
		});

		build_drawer();
		drawer->setVisible(false);
		layout->addWidget(drawer);
	}

	void set_compact_mode(bool compact)
	{
		if (compact_mode == compact) return;
		compact_mode = compact;
		apply_compact_visibility();
	}

	void trigger_identify()
	{
		if (!last_v2) return;
		if (OBSSource source = find_camera_source(uuid))
			camera_dock_identify(source);
	}

	void set_screen_saver_level(int level)
	{
		if (!last_v2) return;
		send_cmd("screen_saver", std::to_string(std::clamp(level, 0, 2)));
	}

	void send_fleet_cue(CueMode mode, const QString &text)
	{
		if (!crew.supported) return;
		send_cue(mode, text, zoom_state);
	}

	void build_drawer()
	{
		auto *d_layout = new QVBoxLayout(drawer);
		d_layout->setContentsMargins(0, 4, 0, 0);
		d_layout->setSpacing(6);

		// Focus box
		focus_box->setObjectName(QStringLiteral("camsureSubCard"));
		auto *f_layout = new QVBoxLayout(focus_box);
		f_layout->setContentsMargins(8, 6, 8, 6);
		f_layout->setSpacing(4);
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
		exposure_box->setObjectName(QStringLiteral("camsureSubCard"));
		auto *e_layout = new QVBoxLayout(exposure_box);
		e_layout->setContentsMargins(8, 6, 8, 6);
		e_layout->setSpacing(4);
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
		color_box->setObjectName(QStringLiteral("camsureSubCard"));
		auto *c_layout = new QVBoxLayout(color_box);
		c_layout->setContentsMargins(8, 6, 8, 6);
		c_layout->setSpacing(4);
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

	void update_status(const std::string &obs_name, const CameraDockStatus &status)
	{
		last_obs_name = obs_name;
		last_role_name = status.role_name;
		last_v2 = status.telemetry.v2;
		last_video_live = status.video_live;
		last_rx_running = status.receiver_running;

		const std::string display = effective_camera_label(obs_name, status.role_name);
		const QString title = QString::fromStdString(display);
		name->setText(title);
		const bool custom_role = !sanitize_role_name(status.role_name).empty() && display != obs_name;
		source_sublabel->setVisible(custom_role);
		if (custom_role)
			source_sublabel->setText(QStringLiteral("Source: %1").arg(QString::fromStdString(obs_name)));
		role_btn->setText(status.role_name.empty() ? QStringLiteral("Role") : QStringLiteral("✎ Role"));

		const char *accent = "#5a6270";
		switch (status.tally) {
		case TallyState::Program:
			accent = "#e53935";
			tally->setText(QStringLiteral("ON AIR"));
			tally->setStyleSheet(QStringLiteral("QLabel { background-color: #d32f2f; color: #ffffff; font-size: 10px; font-weight: bold; border-radius: 9px; padding: 2px 8px; }"));
			break;
		case TallyState::Preview:
			accent = "#2e7d32";
			tally->setText(QStringLiteral("PREVIEW"));
			tally->setStyleSheet(QStringLiteral("QLabel { background-color: #2e7d32; color: #ffffff; font-size: 10px; font-weight: bold; border-radius: 9px; padding: 2px 8px; }"));
			break;
		case TallyState::Idle:
			accent = "#5a6270";
			tally->setText(QStringLiteral("OFF AIR"));
			tally->setStyleSheet(QStringLiteral("QLabel { background-color: #4b525e; color: #e2e6ec; font-size: 10px; font-weight: bold; border-radius: 9px; padding: 2px 8px; }"));
			break;
		case TallyState::Unknown:
			accent = "#815110";
			tally->setText(QStringLiteral("OBS STATUS UNKNOWN"));
			tally->setStyleSheet(QStringLiteral("QLabel { background-color: #815110; color: #ffffff; font-size: 10px; font-weight: bold; border-radius: 9px; padding: 2px 8px; }"));
			break;
		}
		tally_accent = accent;

		update_parameter_chips(status);

		{
			const QSignalBlocker b(mic_toggle);
			mic_toggle->setChecked(status.audio_enabled);
			mic_toggle->setText(status.audio_enabled ? QStringLiteral("Mic On") : QStringLiteral("Mic Off"));
		}

		const bool has_profile = !status.latency_profile.empty();
		latency_combo->setVisible(has_profile);
		if (has_profile) {
			latency_combo->setEnabled(status.latency_profile_editable);
			latency_combo->setToolTip(status.latency_profile_editable
				? QStringLiteral("Wireless jitter / latency profile")
				: QStringLiteral("Stop receiver to change wireless latency profile (applied at receiver launch)"));
			if (!latency_combo->view()->isVisible()) {
				const QSignalBlocker b(latency_combo);
				const int idx = latency_combo->findData(QString::fromStdString(status.latency_profile));
				if (idx >= 0) latency_combo->setCurrentIndex(idx);
			}
		}

		identify->setEnabled(status.telemetry.v2);
		identify->setAccessibleName(QStringLiteral("Identify %1").arg(title));
		dim_btn->setEnabled(status.telemetry.v2);
		dim_btn->setText(status.controls.screen_saver == 2 ? QStringLiteral("Black")
			: status.controls.screen_saver == 1 ? QStringLiteral("Dimmed")
			: QStringLiteral("Dim"));

		rx_toggle->setVisible(status.can_toggle_receiver);
		if (status.can_toggle_receiver)
			rx_toggle->setText(status.receiver_running ? QStringLiteral("Stop") : QStringLiteral("Start"));

		connection->setText(QString::fromStdString(status.connection));
		microphone->setText(QString::fromStdString(status.microphone));
		apply_compact_visibility();

		zoom->setAccessibleName(QStringLiteral("Camera zoom for %1").arg(title));
		const auto &state = status.zoom;
		const bool same_session = zoom_state.nonce == state.nonce && zoom_state.ssrc == state.ssrc;
		zoom_state = state;
		if (!same_session) {
			cue_error->hide();
			last_reply_key = {};
			ack_reply_key = {};
		}
		crew = status.crew;
		cue_button->setAccessibleName(QStringLiteral("Send cue to %1").arg(title));
		cue_button->setToolTip(crew.supported ? QStringLiteral("Send a cue to this camera") :
			QStringLiteral("Cues become available when an updated phone is connected."));
		update_cue_status();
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

class CameraDock final : public QWidget {
	QFrame *overview_header = new QFrame(this);
	QLabel *fleet_summary_label = new QLabel(QStringLiteral("0 Cameras"), overview_header);
	QLabel *fleet_alert_pill = new QLabel(overview_header);
	QPushButton *compact_btn = new QPushButton(QStringLiteral("Compact"), overview_header);
	QComboBox *sort_combo = new QComboBox(overview_header);
	QPushButton *fleet_btn = new QPushButton(QStringLiteral("Fleet"), overview_header);
	QMenu *fleet_menu = new QMenu(fleet_btn);

	QScrollArea *scroll = new QScrollArea(this);
	QWidget *content = new QWidget;
	QVBoxLayout *rows_layout = new QVBoxLayout(content);
	QLabel *empty = new QLabel(QStringLiteral("Add a CamSure Camera source in OBS."), content);
	QTimer timer;
	std::map<std::string, CameraRow *> rows;
	bool compact_mode = false;
	DockSortMode sort_mode = DockSortMode::TallyFirst;

	void update_fleet_header(const FleetSummary &summary)
	{
		QStringList parts;
		parts << QStringLiteral("%1 %2").arg(summary.total).arg(summary.total == 1 ? QStringLiteral("Camera") : QStringLiteral("Cameras"));
		if (summary.total > 0) {
			parts << QStringLiteral("%1 Live").arg(summary.live);
			if (summary.on_air > 0) parts << QStringLiteral("%1 ON AIR").arg(summary.on_air);
			if (summary.preview > 0) parts << QStringLiteral("%1 PVW").arg(summary.preview);
		}
		fleet_summary_label->setText(parts.join(QStringLiteral(" · ")));

		if (summary.urgent_replies > 0) {
			fleet_alert_pill->setText(QStringLiteral("▲ %1 Urgent").arg(summary.urgent_replies));
			fleet_alert_pill->setStyleSheet(chip_style("#9d174d", "#f9a8d4", "#ffffff"));
			fleet_alert_pill->show();
		} else if (summary.warnings > 0) {
			fleet_alert_pill->setText(QStringLiteral("⚠ %1 Alert").arg(summary.warnings));
			fleet_alert_pill->setStyleSheet(chip_style("#b45309", "#fbbf24", "#ffffff"));
			fleet_alert_pill->show();
		} else {
			fleet_alert_pill->hide();
		}
		fleet_btn->setEnabled(summary.total > 0);
	}

	void refresh()
	{
		std::vector<OBSSource> sources;
		obs_enum_sources([](void *context, obs_source_t *source) {
			if (std::strcmp(obs_source_get_id(source), camera_source_id) == 0 && !obs_source_removed(source))
				static_cast<std::vector<OBSSource> *>(context)->emplace_back(source);
			return true;
		}, &sources);

		struct Entry {
			FleetCameraSnapshot snap;
			CameraDockStatus status;
		};
		std::vector<Entry> entries;
		entries.reserve(sources.size());
		std::vector<FleetCameraSnapshot> snapshots;
		snapshots.reserve(sources.size());

		for (const auto &source : sources) {
			if (source && !obs_source_removed(source)) {
				auto status = camera_dock_status(source);
				if (!status.connection.empty()) {
					const char *raw_uuid = obs_source_get_uuid(source);
					const char *raw_name = obs_source_get_name(source);
					FleetCameraSnapshot snap;
					snap.uuid = raw_uuid ? raw_uuid : "";
					snap.source_name = raw_name ? raw_name : "Camera";
					snap.role_name = status.role_name;
					snap.tally = status.tally;
					snap.video_live = status.video_live;
					snap.warning = status.telemetry.v2 && telemetry_has_warning(status.telemetry);
					snap.urgent_reply = status_has_urgent_reply(status);
					snapshots.push_back(snap);
					entries.push_back({std::move(snap), std::move(status)});
				}
			}
		}

		update_fleet_header(summarize_fleet(snapshots));

		std::sort(entries.begin(), entries.end(), [&](const Entry &a, const Entry &b) {
			return compare_fleet_cameras(a.snap, b.snap, sort_mode);
		});

		for (auto row = rows.begin(); row != rows.end();) {
			if (std::none_of(entries.begin(), entries.end(), [&](const Entry &entry) { return entry.snap.uuid == row->first; })) {
				delete row->second;
				row = rows.erase(row);
			} else {
				++row;
			}
		}
		int position = 0;
		for (const auto &entry : entries) {
			auto [it, inserted] = rows.try_emplace(entry.snap.uuid, nullptr);
			if (inserted) {
				it->second = new CameraRow(entry.snap.uuid, content);
				it->second->set_compact_mode(compact_mode);
			}
			auto *row = it->second;
			if (rows_layout->indexOf(row) != position) {
				rows_layout->removeWidget(row);
				rows_layout->insertWidget(position, row);
			}
			row->update_status(entry.snap.source_name, entry.status);
			++position;
		}
		empty->setVisible(entries.empty());
	}

protected:
	void showEvent(QShowEvent *event) override
	{
		QWidget::showEvent(event);
		refresh();
		timer.start();
	}

	void hideEvent(QHideEvent *event) override
	{
		timer.stop();
		QWidget::hideEvent(event);
	}

public:
	CameraDock()
	{
		QSettings settings(QStringLiteral("CamSure"), QStringLiteral("OBS Camera Dock"));
		compact_mode = settings.value(QStringLiteral("compactMode"), false).toBool();
		const int saved_sort = settings.value(QStringLiteral("sortMode"), int(DockSortMode::TallyFirst)).toInt();
		sort_mode = saved_sort == int(DockSortMode::NameAsc) ? DockSortMode::NameAsc : DockSortMode::TallyFirst;

		auto *root = new QVBoxLayout(this);
		root->setContentsMargins(0, 0, 0, 0);
		root->setSpacing(0);

		overview_header->setObjectName(QStringLiteral("camsureOverviewHeader"));
		overview_header->setStyleSheet(QStringLiteral(
			"QFrame#camsureOverviewHeader { border-bottom: 1px solid rgba(128, 128, 128, 0.28); "
			"background-color: rgba(128, 128, 128, 0.06); }"));
		auto *h_layout = new QVBoxLayout(overview_header);
		h_layout->setContentsMargins(10, 6, 10, 6);
		h_layout->setSpacing(4);

		auto *summary_row = new QHBoxLayout;
		summary_row->setSpacing(6);
		auto sum_font = fleet_summary_label->font();
		sum_font.setBold(true);
		fleet_summary_label->setFont(sum_font);
		fleet_summary_label->setTextFormat(Qt::PlainText);
		summary_row->addWidget(fleet_summary_label, 1);
		fleet_alert_pill->setTextFormat(Qt::PlainText);
		fleet_alert_pill->hide();
		summary_row->addWidget(fleet_alert_pill);
		h_layout->addLayout(summary_row);

		auto *controls_row = new QHBoxLayout;
		controls_row->setSpacing(4);
		compact_btn->setCheckable(true);
		compact_btn->setChecked(compact_mode);
		compact_btn->setAutoDefault(false);
		compact_btn->setToolTip(QStringLiteral("Toggle compact multi-camera overview cards"));
		connect(compact_btn, &QPushButton::toggled, this, [this](bool checked) {
			compact_mode = checked;
			QSettings s(QStringLiteral("CamSure"), QStringLiteral("OBS Camera Dock"));
			s.setValue(QStringLiteral("compactMode"), compact_mode);
			for (auto &[_, row] : rows)
				row->set_compact_mode(compact_mode);
		});
		controls_row->addWidget(compact_btn);

		sort_combo->addItem(QStringLiteral("Sort: Tally first"), int(DockSortMode::TallyFirst));
		sort_combo->addItem(QStringLiteral("Sort: Name A–Z"), int(DockSortMode::NameAsc));
		sort_combo->setCurrentIndex(sort_mode == DockSortMode::NameAsc ? 1 : 0);
		connect(sort_combo, qOverload<int>(&QComboBox::currentIndexChanged), this, [this](int idx) {
			sort_mode = idx == 1 ? DockSortMode::NameAsc : DockSortMode::TallyFirst;
			QSettings s(QStringLiteral("CamSure"), QStringLiteral("OBS Camera Dock"));
			s.setValue(QStringLiteral("sortMode"), int(sort_mode));
			refresh();
		});
		controls_row->addWidget(sort_combo, 1);

		fleet_btn->setAutoDefault(false);
		fleet_menu->addAction(QStringLiteral("Identify all live"), this, [this]() {
			for (auto &[_, row] : rows) row->trigger_identify();
		});
		fleet_menu->addSeparator();
		fleet_menu->addAction(QStringLiteral("All Dim"), this, [this]() {
			for (auto &[_, row] : rows) row->set_screen_saver_level(1);
		});
		fleet_menu->addAction(QStringLiteral("All Black"), this, [this]() {
			for (auto &[_, row] : rows) row->set_screen_saver_level(2);
		});
		fleet_menu->addAction(QStringLiteral("All Screen Normal"), this, [this]() {
			for (auto &[_, row] : rows) row->set_screen_saver_level(0);
		});
		fleet_menu->addSeparator();
		fleet_menu->addAction(QStringLiteral("Stand by all"), this, [this]() {
			for (auto &[_, row] : rows) row->send_fleet_cue(CueMode::Instruction, QStringLiteral("Stand by"));
		});
		fleet_btn->setMenu(fleet_menu);
		controls_row->addWidget(fleet_btn);
		h_layout->addLayout(controls_row);

		root->addWidget(overview_header);

		scroll->setWidgetResizable(true);
		scroll->setFrameShape(QFrame::NoFrame);
		scroll->setWidget(content);
		empty->setWordWrap(true);
		rows_layout->setContentsMargins(6, 6, 6, 6);
		rows_layout->setSpacing(6);
		rows_layout->addWidget(empty);
		rows_layout->addStretch();
		root->addWidget(scroll, 1);

		timer.setInterval(500);
		connect(&timer, &QTimer::timeout, this, &CameraDock::refresh);
	}
};

void frontend_event(obs_frontend_event event, void *)
{
	if (event == OBS_FRONTEND_EVENT_EXIT)
		unregister_camera_dock();
	else if (event == OBS_FRONTEND_EVENT_PREVIEW_SCENE_CHANGED || event == OBS_FRONTEND_EVENT_STUDIO_MODE_ENABLED ||
		event == OBS_FRONTEND_EVENT_STUDIO_MODE_DISABLED)
		refresh_preview_tally();
}
}

TallyState obs_camera_tally(obs_source_t *source)
{
	if (!source) return TallyState::Idle;
	if (obs_source_active(source)) return TallyState::Program;
	const char *uuid = obs_source_get_uuid(source);
	if (!uuid) return TallyState::Idle;
	std::lock_guard<std::mutex> lock(preview_mutex);
	return preview_cameras.count(uuid) ? TallyState::Preview : TallyState::Idle;
}

void register_camera_dock()
{
	if (dock_registered || !qobject_cast<QApplication *>(QCoreApplication::instance()) || !obs_frontend_get_main_window())
		return;
	auto *dock = new CameraDock;
	dock_registered = obs_frontend_add_dock_by_id(dock_id, "CamSure", dock);
	if (dock_registered) {
		auto *window = static_cast<QWidget *>(obs_frontend_get_main_window());
		QPointer<QDockWidget> dock_window = window->findChild<QDockWidget *>(QString::fromLatin1(dock_id));
		if (!dock_window)
			dock_window = qobject_cast<QDockWidget *>(dock->parentWidget());
		open_cues_action = static_cast<QAction *>(obs_frontend_add_tools_menu_qaction("CamSure Camera Cues"));
		if (open_cues_action) {
			QObject::connect(open_cues_action, &QAction::triggered, dock, [dock_window]() {
				if (!dock_window) return;
				dock_window->show();
				dock_window->raise();
				if (dock_window->isFloating()) dock_window->activateWindow();
			});
		}
		obs_frontend_add_event_callback(frontend_event, nullptr);
		preview_timer = new QTimer(dock);
		QObject::connect(preview_timer, &QTimer::timeout, dock, refresh_preview_tally);
		preview_timer->start(100);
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
	delete open_cues_action.data();
	preview_timer->stop();
	preview_timer = nullptr;
	{
		std::lock_guard<std::mutex> lock(preview_mutex);
		preview_cameras.clear();
	}
	obs_frontend_remove_event_callback(frontend_event, nullptr);
	obs_frontend_remove_dock(dock_id);
}
}
