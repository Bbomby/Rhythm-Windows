//! Windows media controls (SMTC): the media keys, the volume flyout and the lock screen show
//! and control what Rhythm plays. Button presses are queued; Kotlin polls them.

use std::collections::VecDeque;
use std::sync::Mutex;

use windows::core::{factory, Ref, HSTRING};
use windows::Foundation::TypedEventHandler;
use windows::Media::{
    MediaPlaybackStatus, MediaPlaybackType, SystemMediaTransportControls, SystemMediaTransportControlsButtonPressedEventArgs,
};
use windows::Win32::Foundation::HWND;
use windows::Win32::System::Com::{CoInitializeEx, COINIT_MULTITHREADED};
use windows::Win32::System::WinRT::ISystemMediaTransportControlsInterop;

static SMTC: Mutex<Option<SystemMediaTransportControls>> = Mutex::new(None);
static BUTTONS: Mutex<VecDeque<i32>> = Mutex::new(VecDeque::new());

pub fn init(hwnd: isize) -> Result<(), String> {
    unsafe {
        // the caller's thread may already be in an apartment; either is fine for SMTC
        let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
    }
    let interop = factory::<SystemMediaTransportControls, ISystemMediaTransportControlsInterop>().map_err(|e| e.to_string())?;
    let smtc: SystemMediaTransportControls = unsafe { interop.GetForWindow(HWND(hwnd as *mut _)) }.map_err(|e| e.to_string())?;
    let r = (|| -> windows::core::Result<()> {
        smtc.SetIsEnabled(true)?;
        smtc.SetIsPlayEnabled(true)?;
        smtc.SetIsPauseEnabled(true)?;
        smtc.SetIsNextEnabled(true)?;
        smtc.SetIsPreviousEnabled(true)?;
        smtc.SetIsStopEnabled(true)?;
        smtc.ButtonPressed(&TypedEventHandler::new(
            |_s: Ref<SystemMediaTransportControls>, a: Ref<SystemMediaTransportControlsButtonPressedEventArgs>| {
                if let Ok(a) = a.ok() {
                    if let Ok(b) = a.Button() {
                        if let Ok(mut q) = BUTTONS.lock() {
                            q.push_back(b.0);
                        }
                    }
                }
                Ok(())
            },
        ))?;
        Ok(())
    })();
    r.map_err(|e| e.to_string())?;
    *SMTC.lock().map_err(|e| e.to_string())? = Some(smtc);
    Ok(())
}

/// 0 play, 1 pause, 2 stop, 6 next, 7 previous (SystemMediaTransportControlsButton); -1 when none.
pub fn poll() -> i32 {
    BUTTONS.lock().ok().and_then(|mut q| q.pop_front()).unwrap_or(-1)
}

pub fn update(title: &str, artist: &str, album: &str, playing: bool) -> Result<(), String> {
    let g = SMTC.lock().map_err(|e| e.to_string())?;
    let Some(smtc) = g.as_ref() else { return Ok(()) };
    (|| -> windows::core::Result<()> {
        smtc.SetPlaybackStatus(if playing { MediaPlaybackStatus::Playing } else { MediaPlaybackStatus::Paused })?;
        let du = smtc.DisplayUpdater()?;
        du.SetType(MediaPlaybackType::Music)?;
        let mp = du.MusicProperties()?;
        mp.SetTitle(&HSTRING::from(title))?;
        mp.SetArtist(&HSTRING::from(artist))?;
        mp.SetAlbumTitle(&HSTRING::from(album))?;
        du.Update()
    })()
    .map_err(|e| e.to_string())
}
