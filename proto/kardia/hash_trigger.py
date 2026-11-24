import hashlib
hashstr = hashlib.sha256("TriangleKardia6L".encode('utf-8')).hexdigest()[:16]
print(hashstr)
print("".join("{:02x}".format(ord(c)) for c in hashstr))
