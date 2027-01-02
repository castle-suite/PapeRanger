# Android app

PapeRanger has an app for Android. It opens your server like the browser does, with one thing the
browser can't do: other apps can **share files to PapeRanger**.

It needs Android 10 or later, and a PapeRanger server you can already open in the phone's browser
(see [Installation](installation.md)).

## Install

1. On the phone, download
   [PapeRanger.apk](https://github.com/castle-suite/PapeRanger/releases/latest/download/PapeRanger.apk) from the
   latest release and open it. Android asks you to allow installing apps from your browser.
2. Open PapeRanger and type the address you use in the browser, such as `192.168.0.10:8080` or
   `https://paperanger.example.com`.
3. On recent Android versions, allow access to devices on your network when asked: that's how the
   app reaches a server at home.

## Sharing files to PapeRanger

In the gallery, a file manager or any other app, select one or more files, tap **Share** and pick
PapeRanger. They open in a new document, where you choose the section, title and tags before
saving.

## Away from home

The address must be one the phone can reach from where it is. To use PapeRanger outside your home
network, see [Security](security.md). A sign-in page in front of the server, such as Cloudflare
Access, opens in the app too.

## Changing servers

Open the settings in PapeRanger and tap **Change server**. You can also hold the app's icon on the
home screen and pick it there, which works with any server version.

## Updating

The app shows the server's own pages, so new features arrive when you
update the server. Sharing files to the app needs a server on
v0.6.0 or later; the rest also works with v0.5.0. The app doesn't
update itself: to get a newer one, download it again and install it over the old one.

Every release is signed with the same key, whose SHA-256 fingerprint is:

```
C5:61:8F:95:50:A7:51:26:06:1B:9D:D4:2D:B4:FD:CA
A0:00:1F:40:68:86:6C:AC:E6:A4:C8:87:E5:95:3C:AE
```
