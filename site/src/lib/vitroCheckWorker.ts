import { parentPort, workerData } from "node:worker_threads";
import { checkDashboard } from "./vitroCheck";

// It loaded, so what goes wrong from here on is the dashboard's doing.
parentPort!.postMessage("ready");
// As text: what the worker hands over is small, whatever it read.
const { status, body } = checkDashboard((workerData as { text: string }).text);
parentPort!.postMessage({ status, body: JSON.stringify(body) });
