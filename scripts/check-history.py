"""Run only on a fresh, isolated InsightFeed V10 Chinese QA fixture upgraded to V11."""
import http.client
import json
import os
from urllib.parse import urlencode

token = os.environ['INSIGHTFEED_ADMIN_TOKEN']
if not token.startswith('synthetic-round2-browser-'):
    raise ValueError('Synthetic QA token required')


def check(field, actual, expected):
    if actual != expected:
        raise AssertionError(f'{field}: {actual!a} != {expected!a}')


def request(path, payload=None, expected=200):
    conn = http.client.HTTPConnection('127.0.0.1', int(os.environ['SERVER_PORT']), timeout=10)
    headers = {'Content-Type': 'application/json; charset=utf-8'}
    if payload:
        headers['Authorization'] = 'Bearer ' + token
    body = json.dumps(payload, ensure_ascii=False).encode('utf-8') if payload else None
    conn.request('PUT' if payload else 'GET', path, body, headers)
    response = conn.getresponse()
    check(path, response.status, expected)
    raw = response.read()
    conn.close()
    if expected == 200:
        check(path, response.headers.get_content_type(), 'application/json')
        check(path, response.headers.get_content_charset('utf-8'), 'utf-8')
        return json.loads(raw.decode('utf-8'))


for endpoint in ['/api/sources', '/v3/api-docs', '/api/articles/request-usage']:
    request(endpoint, expected=401)
article = dict(id=1, sourceName='历史来源', title='中文新闻', aiSummary='历史摘要',
               tags=sorted(['经济', '科技', '中文']))
for phase in ['before', 'after']:
    if phase == 'after':
        source = request('/api/sources/1', dict(name='新来源', url='https://example.com/test.xml',
                                                category='qa', enabled=True))
        check('rename', source['name'], '新来源')
    detail = request('/api/articles/1')
    for key, value in article.items():
        check(f'{phase} {key}', detail[key], value)
    query = urlencode(dict(keyword='中文', tag='科技', page=0, size=10))
    check(phase + ' filtered list', request('/api/articles?' + query)['content'], [detail])
    print(phase, detail['sourceName'].encode('utf-8').hex(), 'detail and filtered list OK')
