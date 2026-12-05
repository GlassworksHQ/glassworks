//! Casts to a receiver the way FCast's apps do, through FUTO's sender SDK, and prints what the receiver reports.
//!
//!     urlcast-interop-sender <port> <url>
//!
//! Connects to 127.0.0.1:<port>, loads <url> with a title, then waits for the receiver to say it's playing,
//! pauses, resumes, seeks to 30 s, sets the volume to 0.25 and waits to hear it back, sets the speed to 1.5 and
//! stops. Each step prints a line; any wait that runs out exits 1.
use std::collections::HashMap;
use std::net::{IpAddr, Ipv4Addr};
use std::sync::mpsc::{channel, Receiver, Sender};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use fcast_sender_sdk::context::CastContext;
use fcast_sender_sdk::device::{
    ApplicationInfo, DeviceConnectionState, DeviceEventHandler, DeviceInfo, LoadRequest, MediaTrack,
    MediaTrackType, Metadata, PlaybackState, QueueState, ReceiverError, Source, TrackList,
};

#[derive(Debug, PartialEq)]
enum Event {
    Connected,
    Playing,
    Paused,
    Time(f64),
    Volume(f64),
    Error(String),
}

struct Handler(Mutex<Sender<Event>>);

impl Handler {
    fn send(&self, e: Event) {
        println!("event {e:?}");
        let _ = self.0.lock().unwrap().send(e);
    }
}

impl DeviceEventHandler for Handler {
    fn connection_state_changed(&self, state: DeviceConnectionState) {
        if let DeviceConnectionState::Connected { .. } = state {
            self.send(Event::Connected);
        }
    }
    fn volume_changed(&self, volume: f64) {
        self.send(Event::Volume(volume));
    }
    fn time_changed(&self, time: f64) {
        self.send(Event::Time(time));
    }
    fn playback_state_changed(&self, state: PlaybackState) {
        match state {
            PlaybackState::Playing => self.send(Event::Playing),
            PlaybackState::Paused => self.send(Event::Paused),
            _ => {}
        }
    }
    fn duration_changed(&self, _duration: f64) {}
    fn speed_changed(&self, _speed: f64) {}
    fn source_changed(&self, _source: Source) {}
    fn playback_stopped(&self) {}
    fn playback_error(&self, message: String) {
        self.send(Event::Error(message));
    }
    fn tracks_available(&self, _tracks: Vec<MediaTrack>) {}
    fn track_selected(&self, _id: Option<u32>, _typ: MediaTrackType) {}
    fn tracks_changed(&self, _tracks: TrackList) {}
    fn queue_changed(&self, _queue: QueueState) {}
    fn command_error(&self, _error: ReceiverError) {}
}

fn wait_for(rx: &Receiver<Event>, want: impl Fn(&Event) -> bool, what: &str) {
    loop {
        match rx.recv_timeout(Duration::from_secs(10)) {
            Ok(e) if want(&e) => return,
            Ok(_) => {}
            Err(_) => {
                eprintln!("timed out waiting for {what}");
                std::process::exit(1);
            }
        }
    }
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let port: u16 = args[1].parse().expect("port");
    let url = args[2].clone();

    let context = CastContext::new().expect("runtime");
    let info = DeviceInfo::fcast(
        "Interop".to_owned(),
        vec![IpAddr::V4(Ipv4Addr::LOCALHOST).into()],
        port,
        HashMap::new(),
    );
    let device = context.create_device_from_info(info);
    let (tx, rx) = channel();
    let app = ApplicationInfo {
        name: "urlcast interop".to_owned(),
        version: "1".to_owned(),
        display_name: "Interop sender".to_owned(),
    };
    device.connect(Some(app), Arc::new(Handler(Mutex::new(tx))), 0).expect("connect");
    wait_for(&rx, |e| *e == Event::Connected, "connected");

    device
        .load(
            LoadRequest::Url {
                content_type: "video/mp4".to_owned(),
                url,
                resume_position: Some(5.0),
                speed: None,
                volume: Some(0.5),
                metadata: Some(Metadata { title: Some("Interop".to_owned()), thumbnail_url: None }),
                request_headers: Some(HashMap::from([("Referer".to_owned(), "https://example.com/".to_owned())])),
            },
            None,
        )
        .expect("load");
    wait_for(&rx, |e| *e == Event::Playing, "playing");
    wait_for(&rx, |e| *e == Event::Time(12.5), "the time the receiver reports");
    println!("step loaded");

    device.pause_playback().expect("pause");
    wait_for(&rx, |e| *e == Event::Paused, "paused");
    device.resume_playback().expect("resume");
    wait_for(&rx, |e| *e == Event::Playing, "playing again");
    device.seek(30.0).expect("seek");
    device.change_volume(0.25).expect("volume");
    wait_for(&rx, |e| *e == Event::Volume(0.25), "the volume back");
    device.change_speed(1.5).expect("speed");
    device.stop_playback().expect("stop");
    std::thread::sleep(Duration::from_millis(500));
    device.disconnect().expect("disconnect");
    println!("step done");
}
