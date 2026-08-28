# Goal
- android app: Capacitor web app
- probably simple android app with permissions, since the app will be a web app, gated by Soil scafold(currently only imagine an cover.png inside subdirectory will be read by launcher app, and its readme.md will be shown as its description)

# Concept
Soil is a hosting web app like httpd. user can deploy app just by add a directory in its var/www/. I imagine it like emulator, where user is installing rom, in soil, they add directory to be an app.

to manage that filesystem I plan to have ssh and webdav access to app storage.
Soil => Host => Emulation Station => hypervisor
Plants => App => Mame64 => virtual machine

# Capabilities
- min run/render vanilla html,js, css as an app inside soil app, capacitor says to able to run svelte app in it, so other js framework might also works.
- download a directory and its content from github repo
- run webserver (access via browser via network), run ssh server/webdav to manage plants on soil.
- on ps vita, we install pkg manager, i also planing to had a launcher so index.html on root will render all the root subdir like  emulation station UI (this mean that this launcher is actually a plant app on soil)

# Use Case
- I plan to add a launcher, game and code editor, as its bundled plant(removeable just by delete it from webserver root dir)
- I also imagine a usefull permission to make a sync clipboard between soil and pc/mac(probably via simple rust app),
- with editor is one of the plant, I also had idea to have serialport connection permission(so it can communicate to usb connected esp32/arduino) with other permission that probably worth to add(Camera/Location)
