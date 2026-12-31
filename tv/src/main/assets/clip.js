'use strict';
// Le clip du morceau, toujours muet. Android appelle __do et __state ; cette page ne peut rien appeler.
let player = null, live = false, id = '', at = 0, playing = true, failed = '', went = '';
function make() {
  if (player || !id || !window.YT || !YT.Player) return;
  went = id;
  player = new YT.Player('yt', {
    width: '100%', height: '100%', videoId: id, host: 'https://www.youtube.com',
    playerVars: { autoplay: 1, mute: 1, controls: 0, disablekb: 1, fs: 0, rel: 0, playsinline: 1, iv_load_policy: 3, hl: 'fr', start: Math.floor(at), origin: location.origin },
    events: {
      onReady: e => { live = true; e.target.mute(); if (went !== id) load(); else if (playing) e.target.playVideo(); },
      onStateChange: e => { if (e.data === 1) { player.mute(); noCaptions(); if (!playing) player.pauseVideo(); } },
      onApiChange: noCaptions,
      onError: () => { failed = went; },
    },
  });
}
function noCaptions() { try { player.setOption('captions', 'track', {}); player.unloadModule('captions'); } catch (e) { /* pas encore là */ } }
function load() { went = id; player.loadVideoById({ videoId: id, startSeconds: at }); player.mute(); }
window.onYouTubeIframeAPIReady = make;
window.__do = o => {
  if (o.playing !== undefined) playing = o.playing;
  if (o.id !== undefined && o.id !== id) { id = o.id; at = o.at || 0; failed = ''; if (live) load(); else make(); }
  else if (live && o.seek !== undefined) player.seekTo(o.seek, true);
  if (live && o.playing !== undefined) o.playing ? player.playVideo() : player.pauseVideo();
};
window.__state = () => JSON.stringify({ id: went, failed: !!failed && failed === id, state: live ? player.getPlayerState() : -2, at: live ? player.getCurrentTime() || 0 : 0, duration: live ? player.getDuration() || 0 : 0 });
{ const s = document.createElement('script'); s.src = 'https://www.youtube.com/iframe_api'; s.onerror = () => { failed = id; }; document.body.append(s); }
