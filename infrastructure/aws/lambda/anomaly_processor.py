"""Persist high-traffic EventBridge events as idempotent anomaly observations."""

import json
import os

import boto3

dynamodb = boto3.resource("dynamodb")
table = dynamodb.Table(os.environ["RESULTS_TABLE"])
retention_seconds = int(os.environ.get("RETENTION_SECONDS", "7776000"))


def handler(event, context):
    detail = event.get("detail") or {}
    if detail.get("eventType") != "HIGH_TRAFFIC":
        return {"stored": False, "reason": "unsupported event type"}

    snapshot_time = int(detail["snapshotTime"])
    event_id = detail.get("eventId") or f"HIGH_TRAFFIC#{snapshot_time}"
    result = {
        "resultType": "HIGH_TRAFFIC",
        "resultId": event_id,
        "hourKey": detail["hourKey"],
        "snapshotTime": snapshot_time,
        "flightCount": int(detail["flightCount"]),
        "airborneCount": int(detail.get("airborneCount", 0)),
        "onGroundCount": int(detail.get("onGroundCount", 0)),
        "airlinePrefixFrequency": detail.get("airlinePrefixFrequency", {}),
        "eventBridgeId": event.get("id", ""),
        "expiresAt": snapshot_time + retention_seconds,
    }
    table.put_item(Item={
        "resultType": result["resultType"],
        "resultId": result["resultId"],
        "hourKey": result["hourKey"],
        "snapshotTime": result["snapshotTime"],
        "expiresAt": result["expiresAt"],
        "payload": json.dumps(result, separators=(",", ":")),
    })
    return {"stored": True, "resultId": event_id}
