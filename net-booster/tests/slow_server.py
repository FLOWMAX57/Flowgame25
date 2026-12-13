"""سيرفر ملفات بطيء يدعم Range، لاختبار الإيقاف والاستكمال."""
import hashlib, http.server, json, random, re, sys, time

DATA = random.Random(1).randbytes(12_000_000)


class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        # ملفات اختبار التحديث
        if self.path in ('/version.json', '/update-new.apk'):
            body = open('update-new.apk', 'rb').read()
            if self.path == '/version.json':
                body = json.dumps({'versionCode': 2, 'versionName': '0.0.2', 'apk': 'update-new.apk',
                                   'sha256': hashlib.sha256(body).hexdigest()}).encode()
            self.send_response(200)
            self.send_header('Content-Length', str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        m = re.match(r'bytes=(\d+)-(\d+)', self.headers.get('Range', ''))
        start, end = (int(m[1]), int(m[2])) if m else (0, len(DATA) - 1)
        self.send_response(206 if m else 200)
        if m:
            self.send_header('Content-Range', f'bytes {start}-{end}/{len(DATA)}')
        self.send_header('Content-Length', str(end - start + 1))
        self.end_headers()
        try:
            for i in range(start, end + 1, 16384):
                self.wfile.write(DATA[i:min(i + 16384, end + 1)])
                time.sleep(1.0)  # حوالي 16KB/s لكل اتصال
        except (BrokenPipeError, ConnectionResetError):
            pass

    def log_message(self, *args):
        pass


if __name__ == '__main__':
    if '--sha' in sys.argv:
        print(hashlib.sha256(DATA).hexdigest())
    else:
        http.server.ThreadingHTTPServer(('0.0.0.0', 8765), Handler).serve_forever()
