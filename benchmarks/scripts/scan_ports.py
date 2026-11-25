import socket
import concurrent.futures

ip = "192.168.0.26"
open_ports = []

def check_port(port):
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.settimeout(0.2)
        if s.connect_ex((ip, port)) == 0:
            return port
    return None

with concurrent.futures.ThreadPoolExecutor(max_workers=100) as executor:
    results = executor.map(check_port, range(30000, 50000))
    for r in results:
        if r:
            open_ports.append(r)

print("Open ports on", ip, ":", open_ports)
