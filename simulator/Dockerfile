FROM python:3.12-slim
WORKDIR /sim
RUN pip install --no-cache-dir fastapi uvicorn httpx
COPY fw_simulator.py .
CMD ["uvicorn", "fw_simulator:app", "--host", "0.0.0.0", "--port", "9000", "--no-access-log"]
