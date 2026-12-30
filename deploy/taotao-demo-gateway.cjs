const http = require('node:http');
const net = require('node:net');

const host = '127.0.0.1';
const gatewayPort = 8082;
const existingPort = 8080;
const demoPort = 8081;
const apiPath = '/api/v1/campus-taotao';
const demoPath = '/demo' + apiPath;

const studentRoutes = {
  GET: [
    /^\/trade\/[1-9]\d*$/,
    /^\/(?:trade|goods|goods\/categories|goods\/search|goods\/draft|messages|feedback|userInfo)$/,
    /^\/goods\/[1-9]\d*(?:\/trade)?$/,
    /^\/goods\/draft\/[A-Za-z0-9_-]+$/,
    /^\/messages\/[1-9]\d*$/,
    /^\/user\/(?:info|favorites|blacklist|goods\/(?:sell|bought|buy))$/,
    /^\/user\/[A-Za-z0-9_-]+\/home$/,
    /^\/ws\/messages\/(?:info|websocket|iframe(?:-[A-Za-z0-9._-]+)?\.html)$/,
    /^\/ws\/messages\/\d{3}\/[A-Za-z0-9_-]+\/(?:websocket|eventsource|htmlfile|jsonp)$/,
  ],
  POST: [
    /^\/(?:login|logout|trade|goods|goods\/draft|feedback|evaluate\/trade)$/,
    /^\/goods\/[1-9]\d*\/favorite$/,
    /^\/messages\/[1-9]\d*(?:\/media)?$/,
    /^\/messages\/goods\/[1-9]\d*\/contact$/,
    /^\/trade\/[1-9]\d*\/(?:withdraw|reject|accept|complete|cancel)$/,
    /^\/user\/[A-Za-z0-9_-]+\/(?:blacklist|report)$/,
    /^\/ws\/messages\/\d{3}\/[A-Za-z0-9_-]+\/(?:xhr|xhr_streaming|xhr_send|jsonp_send)$/,
  ],
  PUT: [
    /^\/messages\/unread\/clear$/,
    /^\/messages\/[1-9]\d*\/read$/,
    /^\/user\/goods\/[1-9]\d*(?:\/offline)?$/,
  ],
  DELETE: [
    /^\/goods\/[1-9]\d*\/favorite$/,
    /^\/goods\/draft\/[A-Za-z0-9_-]+$/,
    /^\/user\/goods\/[1-9]\d*$/,
    /^\/user\/[A-Za-z0-9_-]+\/blacklist$/,
  ],
};
const socketPath = /^\/ws\/messages\/(?:websocket|\d{3}\/[A-Za-z0-9_-]+\/websocket)$/;
const demoOverrides = new Set([
  'forwarded', 'x-original-url', 'x-rewrite-url', 'x-http-method-override',
  'x-method-override', 'x-http-method',
]);

function targetFor(request, upgrade) {
  if (!request.url.startsWith('/')) return null;
  const queryIndex = request.url.indexOf('?');
  const path = queryIndex < 0 ? request.url : request.url.slice(0, queryIndex);
  if (path !== '/demo' && !path.startsWith('/demo/')) {
    return { port: existingPort, url: request.url };
  }
  if (!path.startsWith(demoPath + '/')) return null;

  const suffix = path.slice(demoPath.length);
  const method = request.method === 'HEAD' ? 'GET' : request.method;
  const requestedMethod = request.headers['access-control-request-method'];
  const methods = method === 'OPTIONS'
    ? (requestedMethod ? [requestedMethod] : Object.keys(studentRoutes))
    : [method];
  const allowed = upgrade
    ? method === 'GET' && socketPath.test(suffix)
    : methods.some((name) => Object.hasOwn(studentRoutes, name)
        && studentRoutes[name].some((route) => route.test(suffix)));
  if (!allowed) return null;

  return { port: demoPort, url: request.url.slice('/demo'.length), demo: true };
}

function demoHeader(name) {
  const normalized = name.toLowerCase();
  return !normalized.startsWith('x-forwarded-') && !demoOverrides.has(normalized);
}

function status(response, code, message) {
  response.writeHead(code, { 'Content-Type': 'application/json; charset=utf-8' });
  response.end(JSON.stringify({ code, msg: message }));
}

const server = http.createServer((request, response) => {
  const target = targetFor(request, false);
  if (!target) {
    request.resume();
    status(response, 404, '演示入口未开放此接口');
    return;
  }
  const headers = target.demo
    ? Object.fromEntries(Object.entries(request.headers).filter(([name]) => demoHeader(name)))
    : request.headers;
  const upstream = http.request({
    host, port: target.port, path: target.url, method: request.method, headers,
  }, (result) => {
    response.writeHead(result.statusCode, result.headers);
    result.pipe(response);
  });
  upstream.setTimeout(65_000, () => upstream.destroy(new Error('Upstream timeout')));
  upstream.on('error', () => {
    if (response.headersSent) response.destroy();
    else status(response, 502, '后端暂不可用');
  });
  response.on('close', () => {
    if (!response.writableFinished) upstream.destroy();
  });
  request.pipe(upstream);
});

server.on('upgrade', (request, socket, head) => {
  const target = targetFor(request, true);
  socket.on('error', () => socket.destroy());
  if (!target) {
    socket.end('HTTP/1.1 404 Not Found\r\nConnection: close\r\nContent-Length: 0\r\n\r\n');
    return;
  }
  socket.pause();
  const upstream = net.connect(target.port, host);
  const deadline = setTimeout(() => upstream.destroy(), 8_000);
  upstream.once('connect', () => {
    clearTimeout(deadline);
    const lines = [request.method + ' ' + target.url + ' HTTP/' + request.httpVersion];
    for (let index = 0; index < request.rawHeaders.length; index += 2) {
      const name = request.rawHeaders[index];
      if (!target.demo || demoHeader(name)) lines.push(name + ': ' + request.rawHeaders[index + 1]);
    }
    upstream.write(lines.join('\r\n') + '\r\n\r\n');
    if (head.length) upstream.write(head);
    socket.pipe(upstream).pipe(socket);
    socket.resume();
  });
  upstream.on('error', () => socket.destroy());
  upstream.on('close', () => {
    clearTimeout(deadline);
    socket.destroy();
  });
  socket.on('close', () => upstream.destroy());
});

server.listen(gatewayPort, host, () => {
  process.stdout.write('Taotao demo gateway listening on ' + host + ':' + gatewayPort + '\n');
});
