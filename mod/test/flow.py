# A fast TCP flow for the pause test (job speed limits don't apply to loopback, so the server runs in WSL).
#   python3 flow.py serve PORT SECONDS          sends zeros to each client as fast as it takes them
#   python  flow.py recv  HOST PORT SECONDS [DELAY]   waits DELAY seconds, connects and reads until the time is up
import socket
import sys
import time

mode = sys.argv[1]
if mode == 'serve':
    import threading
    port, secs = int(sys.argv[2]), float(sys.argv[3])
    s = socket.socket()
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind(('0.0.0.0', port))
    s.listen(8)
    t0 = time.time()
    print('listening', flush=True)

    def feed(c):   # one client (it may come back after a dropped connection)
        buf = b'\0' * 65536
        try:
            while time.time() - t0 < secs:
                c.sendall(buf)
        except OSError:
            pass
        c.close()

    while time.time() - t0 < secs:
        s.settimeout(max(0.1, secs - (time.time() - t0)))
        try:
            c, _ = s.accept()
        except OSError:
            break
        threading.Thread(target=feed, args=(c,), daemon=True).start()
else:
    host, port, secs = sys.argv[2], int(sys.argv[3]), float(sys.argv[4])
    if len(sys.argv) > 5:
        time.sleep(float(sys.argv[5]))   # lets the test park this process before its socket exists
    c = socket.create_connection((host, port))
    c.settimeout(1.0)
    t0 = time.time()
    while time.time() - t0 < secs:
        try:
            if not c.recv(65536):
                break
        except socket.timeout:
            pass
