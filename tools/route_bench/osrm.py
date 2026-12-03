"""Клиент СВОЕГО OSRM проекта: только чтение, кэш на диске, не чаще 2 запросов в секунду
и потолок числа сетевых запросов на весь кэш (счётчик хранится рядом с ответами)."""
import hashlib
import json
import os
import time
import urllib.error
import urllib.request

BASE = 'https://soulmed.uz/radarmap/osrm'
MIN_INTERVAL = 0.55
MAX_MATCH_POINTS = 100


class Budget(Exception):
    pass


class Client:
    def __init__(self, cache_dir, max_requests=600, base=BASE, fetch=None, sleep=time.sleep):
        self.cache_dir, self.base = cache_dir, base
        self.max_requests = max_requests
        self.fetch = fetch or self._fetch
        self.sleep = sleep
        self.last = 0.0
        os.makedirs(cache_dir, exist_ok=True)
        self.counter_path = os.path.join(cache_dir, 'requests.count')

    def _count(self):
        try:
            with open(self.counter_path) as f:
                return int(f.read().strip() or 0)
        except FileNotFoundError:
            return 0

    def _bump(self):
        n = self._count() + 1
        with open(self.counter_path, 'w') as f:
            f.write(str(n))
        return n

    @staticmethod
    def _fetch(url):
        req = urllib.request.Request(url, headers={'User-Agent': 'route-bench'})
        try:
            with urllib.request.urlopen(req, timeout=30) as r:
                return json.loads(r.read())
        except urllib.error.HTTPError as e:
            body = e.read()
            try:
                return json.loads(body)
            except ValueError:
                return {'code': f'HTTP{e.code}'}

    def get(self, url):
        key = hashlib.sha1(url.encode()).hexdigest()
        path = os.path.join(self.cache_dir, key + '.json')
        if os.path.exists(path):
            with open(path) as f:
                return json.load(f)
        if self._count() >= self.max_requests:
            raise Budget(f'исчерпан потолок {self.max_requests} запросов')
        wait = self.last + MIN_INTERVAL - time.monotonic()
        if wait > 0:
            self.sleep(wait)
        self.last = time.monotonic()
        self._bump()
        data = self.fetch(url)
        if data.get('code') in ('Ok', 'NoRoute', 'NoMatch', 'NoSegment', 'TooBig'):
            tmp = path + '.tmp'
            with open(tmp, 'w') as f:
                json.dump(data, f)
            os.replace(tmp, path)
        return data

    def route(self, a, b):
        """a, b — (lat, lon)."""
        url = (f'{self.base}/route/v1/driving/{a[1]:.6f},{a[0]:.6f};{b[1]:.6f},{b[0]:.6f}'
               '?overview=full&geometries=geojson&steps=true'
               '&annotations=duration,distance,nodes&alternatives=false')
        return self.get(url)

    def match(self, pts, radius_fn):
        """pts — [(t, lat, lon, v)], не больше MAX_MATCH_POINTS."""
        assert len(pts) <= MAX_MATCH_POINTS
        coords = ';'.join(f'{p[2]:.6f},{p[1]:.6f}' for p in pts)
        ts = ';'.join(str(int(round(p[0]))) for p in pts)
        rad = ';'.join(str(radius_fn(p)) for p in pts)
        url = (f'{self.base}/match/v1/driving/{coords}?overview=full&geometries=geojson'
               f'&annotations=duration,distance,nodes&timestamps={ts}&radiuses={rad}'
               '&gaps=ignore&tidy=false&steps=false')
        return self.get(url)
