from PIL import Image, ImageDraw
img = Image.new("RGBA", (256, 256), (0, 0, 0, 0)); d = ImageDraw.Draw(img)
d.ellipse((8, 8, 248, 248), fill=(21, 21, 23, 255), outline=(235, 238, 245, 255), width=12)
d.pieslice((55, 105, 201, 215), 0, 180, fill=(150, 154, 166, 255))
d.arc((52, 48, 204, 204), 190, 255, fill=(255, 255, 255, 255), width=16)
img.save("hobab.ico", sizes=[(16, 16), (32, 32), (48, 48), (256, 256)])
