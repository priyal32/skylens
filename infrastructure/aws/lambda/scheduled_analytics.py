"""Summarize stored observations for the most recently completed UTC hour."""

import json
import os
from datetime import datetime, timedelta, timezone

import boto3
from boto3.dynamodb.conditions import Key

dynamodb = boto3.resource("dynamodb")
analytics_table = dynamodb.Table(os.environ["ANALYTICS_TABLE"])
results_table = dynamodb.Table(os.environ["RESULTS_TABLE"])
retention_seconds = int(os.environ.get("RETENTION_SECONDS", "7776000"))


def handler(event, context):
    now = datetime.now(timezone.utc)
    hour_start = now.replace(minute=0, second=0, microsecond=0) - timedelta(hours=1)
    hour_key = hour_start.strftime("%Y-%m-%dT%H:00Z")

    response = analytics_table.query(
        KeyConditionExpression=Key("hourKey").eq(hour_key),
        ProjectionExpression="snapshotTime, flightCount, airborneCount, onGroundCount, airlinePrefixFrequency",
    )
    rows = response.get("Items", [])
    while "LastEvaluatedKey" in response:
        response = analytics_table.query(
            KeyConditionExpression=Key("hourKey").eq(hour_key),
            ProjectionExpression="snapshotTime, flightCount, airborneCount, onGroundCount, airlinePrefixFrequency",
            ExclusiveStartKey=response["LastEvaluatedKey"],
        )
        rows.extend(response.get("Items", []))

    counts = [int(row.get("flightCount", 0)) for row in rows]
    prefix_totals = {}
    for row in rows:
        for prefix, count in row.get("airlinePrefixFrequency", {}).items():
            prefix_totals[prefix] = prefix_totals.get(prefix, 0) + int(count)

    result_id = hour_key
    summary = {
        "resultType": "HOURLY_SUMMARY",
        "resultId": result_id,
        "hourKey": hour_key,
        "snapshotCount": len(rows),
        "averageObservedFlights": (sum(counts) / len(counts)) if counts else 0,
        "peakObservedFlights": max(counts, default=0),
        "averageAirborneFlights": (sum(int(row.get("airborneCount", 0)) for row in rows) / len(rows)) if rows else 0,
        "topAirlinePrefixes": dict(sorted(prefix_totals.items(), key=lambda pair: (-pair[1], pair[0]))[:10]),
        "generatedAt": now.isoformat(),
        "expiresAt": int(now.timestamp()) + retention_seconds,
    }
    results_table.put_item(Item={
        "resultType": summary["resultType"],
        "resultId": result_id,
        "hourKey": hour_key,
        "expiresAt": summary["expiresAt"],
        "payload": json.dumps(summary, separators=(",", ":")),
    })
    return summary
