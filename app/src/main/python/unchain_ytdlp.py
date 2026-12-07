"""Bridge between the app and yt-dlp.

Everything arrives as data - a URL and a JSON object of options - and goes to yt-dlp's Python API.
No shell and no command line is involved.
"""

import json
import math
import os
import sys
import threading
import time

# Defense in depth: even a bug on the app side cannot switch on options outside this list
# (exec, plugins, cookies, config files, external downloaders...).
ALLOWED_OPTIONS = frozenset({
    'cachedir', 'concurrent_fragment_downloads', 'continuedl', 'enable_file_urls', 'extract_flat',
    'extractor_retries', 'ffmpeg_location', 'format', 'format_sort', 'fragment_retries',
    'hls_prefer_native', 'js_runtimes', 'merge_output_format', 'no_color', 'noplaylist', 'outtmpl',
    'paths', 'playlistend', 'proxy', 'quiet', 'ratelimit', 'remote_components', 'retries',
    'skip_download', 'skip_unavailable_fragments', 'socket_timeout', 'subtitleslangs',
    'subtitlesformat', 'updatetime', 'writeautomaticsub', 'writesubtitles', 'writethumbnail',
})

_HEAVY_KEYS = frozenset({
    'cookies', 'downloader_options', 'fragments', 'heatmap', 'http_headers', 'thumbnails',
    'chapters', 'tags', 'categories', '_format_sort_fields',
})

_local = threading.local()
_processes = {}
_lock = threading.Lock()


def configure(archive=None, library_dir=None):
    """Prepares the process. `archive` is an installed yt-dlp update, or None for the bundled one."""
    os.environ['YTDLP_NO_PLUGINS'] = '1'
    if library_dir:
        os.environ['LD_LIBRARY_PATH'] = library_dir
    return use_archive(archive)


def use_archive(archive):
    """Switches engine. Raises when the new one cannot be imported, so the caller can go back."""
    sys.path[:] = [entry for entry in sys.path if not entry.endswith('/yt-dlp.zip')]
    for name in list(sys.modules):
        if name.split('.')[0] in ('yt_dlp', 'yt_dlp_ejs'):
            del sys.modules[name]
    if archive:
        sys.path.insert(0, archive)
    sys.path_importer_cache.clear()
    import yt_dlp  # noqa: F401  (fails early on a broken update)
    return version()


def version():
    from yt_dlp.version import __version__
    return __version__


def environment():
    return 'Python %s' % sys.version.split()[0]


def _track_processes():
    """Remembers the helper processes each call starts, so that cancel() can stop them."""
    from yt_dlp.utils import Popen

    original = Popen.__init__
    if getattr(original, '_unchain', False):
        return

    def init(self, *args, **kwargs):
        original(self, *args, **kwargs)
        call_id = getattr(_local, 'call_id', None)
        if call_id:
            with _lock:
                _processes.setdefault(call_id, []).append(self)

    init._unchain = True
    Popen.__init__ = init


def cancel(call_id):
    with _lock:
        processes = list(_processes.get(call_id, ()))
    for process in processes:
        try:
            process.kill()
        except OSError:
            pass


class _Logger:
    def __init__(self, call):
        self.call = call
        self.errors = []

    def debug(self, message):
        pass

    def info(self, message):
        pass

    def warning(self, message):
        self._send('warning', message)

    def error(self, message):
        self.errors.append(str(message))
        self._send('error', message)

    def _send(self, level, message):
        self.call.onEvent(json.dumps({'status': 'log', 'level': level, 'message': str(message)[:600]}))


def _finite(value):
    return isinstance(value, (int, float)) and math.isfinite(value)


def _hooks(call):
    from yt_dlp.utils import DownloadCancelled

    last = [0.0]

    def progress(data):
        if call.isCancelled():
            raise DownloadCancelled()
        now = time.monotonic()
        if data.get('status') == 'downloading' and now - last[0] < 0.3:
            return
        last[0] = now
        event = {'status': data.get('status'), 'file': os.path.basename(data.get('filename') or '')}
        for key in ('downloaded_bytes', 'total_bytes', 'total_bytes_estimate', 'speed', 'eta',
                    'fragment_index', 'fragment_count'):
            if _finite(data.get(key)):
                event[key] = data[key]
        call.onEvent(json.dumps(event))

    def postprocessor(data):
        if call.isCancelled():
            raise DownloadCancelled()
        if data.get('status') == 'started' and data.get('postprocessor') != 'MoveFiles':
            call.onEvent(json.dumps({'status': 'processing'}))

    return progress, postprocessor


def _trim(value, depth=0):
    """Drops what the app does not read, including anything that could carry session secrets."""
    if isinstance(value, dict):
        result = {}
        for key, item in value.items():
            if key in _HEAVY_KEYS:
                continue
            if key == 'automatic_captions' and isinstance(item, dict):
                result[key] = {language: [{'name': (tracks or [{}])[0].get('name')}]
                               for language, tracks in item.items()}
                continue
            if key == 'entries' and depth > 1:
                continue
            result[key] = _trim(item, depth + 1)
        return result
    if isinstance(value, list):
        return [_trim(item, depth + 1) for item in value[:600]]
    if isinstance(value, float) and not math.isfinite(value):
        return None
    return value


def _download_result(ydl, info):
    if info.get('_type') in ('playlist', 'multi_video'):
        entries = [entry for entry in (info.get('entries') or []) if entry]
        if not entries:
            raise ValueError('no video could be found')
        info = entries[0]
    downloads = info.get('requested_downloads') or []
    path = downloads[0].get('filepath') if downloads else info.get('filepath')
    subtitles = [track.get('filepath') for track in (info.get('requested_subtitles') or {}).values()
                 if track.get('filepath')]
    thumbnails = [item.get('filepath') for item in (info.get('thumbnails') or []) if item.get('filepath')]
    return {
        'file': path,
        'subtitles': subtitles,
        'thumbnail': thumbnails[-1] if thumbnails else None,
        'info': _trim(ydl.sanitize_info(info)),
    }


def _run(url, options_json, call, download):
    import yt_dlp
    from yt_dlp.utils import DownloadCancelled

    _track_processes()
    options = {key: value for key, value in json.loads(options_json).items() if key in ALLOWED_OPTIONS}
    logger = _Logger(call)
    progress, postprocessor = _hooks(call)
    options.update(logger=logger, noprogress=True, progress_hooks=[progress],
                   postprocessor_hooks=[postprocessor])
    call_id = call.getId()
    _local.call_id = call_id
    try:
        with yt_dlp.YoutubeDL(options) as ydl:
            original_urlopen = ydl.urlopen

            def urlopen(request):
                # Extraction has no progress hook: this is where it notices a cancellation.
                if call.isCancelled():
                    raise DownloadCancelled()
                return original_urlopen(request)

            ydl.urlopen = urlopen
            info = ydl.extract_info(url, download=download)
            if info is None:
                return json.dumps({'error': logger.errors[-1] if logger.errors else 'no information'})
            result = _download_result(ydl, info) if download else _trim(ydl.sanitize_info(info))
            return json.dumps({'ok': result}, default=str)
    except DownloadCancelled:
        return json.dumps({'error': 'cancelled'})
    except Exception as error:  # yt-dlp raises many types; the app classifies the message
        return json.dumps({'error': str(error) or error.__class__.__name__})
    finally:
        _local.call_id = None
        with _lock:
            _processes.pop(call_id, None)


def extract(url, options_json, call):
    return _run(url, options_json, call, download=False)


def download(url, options_json, call):
    return _run(url, options_json, call, download=True)
