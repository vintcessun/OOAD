#!/usr/bin/env python3
"""在 manager 上验证 HTTPS、双平面会话和课程对象访问，不打印令牌或密码。"""
import json, ssl, urllib.request, urllib.error, pathlib, sys
root = pathlib.Path(__file__).resolve().parent / 'private'
ctx = ssl.create_default_context(cafile=str(root/'tls.crt'))
passed = True

def call(port, path, data=None, token=None, expect=(200,), method=None):
    global passed
    req = urllib.request.Request('https://127.0.0.1:%s%s' % (port,path),
        data=json.dumps(data).encode() if data is not None else None,
        headers={'Content-Type':'application/json', **({'Authorization':'Bearer '+token} if token else {})},
        method=method)
    try:
        response = urllib.request.urlopen(req, context=ctx, timeout=25)
    except urllib.error.HTTPError as e:
        response = e
    raw = response.read()
    try:
        value = json.loads(raw)
    except ValueError:
        value = {}
    code = value.get('code', '') if isinstance(value,dict) else ''
    print(port, path, response.status, code, flush=True)
    if response.status not in expect:
        passed = False
    return value

for port in [8443,9443]:
    call(port, '/healthz')
    call(port, '/.well-known/jwks.json')
    call(port, '/integration/authorities', expect=(403,))
    call(port, '/actuator/health', expect=(404,))
password = (root/'admin-password').read_text().strip()
token=call(8443,'/auth/login',dict(username='admin',password=password,systems=['rbac-center'])).get('accessToken')
if token:
    call(8443,'/auth/me',token=token)
    call(8443,'/auth/session/active-roles',token=token)
    roles = call(8443,'/api/v1/role-hierarchy',token=token).get('data',{}).get('roles',[])
    dean = next(role for role in roles if role['code']=='COLLEGE_DEAN')
    call(8443,'/api/v1/roles/'+str(dean['id'])+'/grants/course-project-management',token=token)
    call(8443,'/api/v1/systems/course-project-management/constraints',token=token)
    for category in ['OPERATION','SECURITY']:
        call(8443,'/api/v1/system-logs?logCategory='+category+'&pageSize=2',token=token)
    call(8443,'/api/v1/audit-logs?pageSize=2',token=token)
    for action in ['evaluations','explanations']:
        call(8443,'/api/v1/authorization/'+action,
             dict(systemCode='course-project-management',userId=2,apiOperationId='CR'), token)
    call(8443,'/auth/logout',{},token,(200,204))
    call(8443,'/auth/me',token=token,expect=(401,))
else:
    passed=False
for user, role, secret in [('T1001','teacher','teacher'),('20260001','student','student'), ('admin','teacher','admin')]:
    password=(root/(secret+'-password')).read_text().strip()
    login=call(9443,'/api/login',dict(account=user,role=role,password=password))
    token=login.get('accessToken')
    if not token:
        passed=False
        continue
    call(9443,'/auth/me',token=token)
    call(9443,'/api/me',token=token)
    call(9443,'/api/terms',token=token)
    if role=='student':
        call(9443,'/api/me/courses',token=token)
        call(9443,'/api/admin/courses',token=token,expect=(403,))
    else:
        call(9443,'/api/teacher/courses',token=token)
        if user=='admin':
            if not call(9443,'/auth/permissions/MTE',token=token).get('allowed'):
                passed=False
            call(9443,'/api/teachers',token=token)
            call(9443,'/api/audit-logs',token=token)
    call(9443,'/auth/logout',{},token,(200,204))
sys.exit(0 if passed else 1)
