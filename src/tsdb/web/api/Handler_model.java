package tsdb.web.api;

import java.io.IOException;
import java.rmi.RemoteException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.UserIdentity;
import org.json.JSONWriter;
import org.tinylog.Logger;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import tsdb.TsDBFactory;
import tsdb.component.Region;
import tsdb.component.Sensor;
import tsdb.dsl.FormulaBuilder;
import tsdb.dsl.FormulaPrintFormulaVisistor;
import tsdb.dsl.FormulaToJsonTreeVisitor;
import tsdb.dsl.FormulaToStringVisitor;
import tsdb.dsl.FormulaUnifyVisitor;
import tsdb.dsl.formula.Formula;
import tsdb.dsl.printformula.PrintFormula;
import tsdb.dsl.printformula.PrintFormulaToJsonVisitor;
import tsdb.remote.GeneralStationInfo;
import tsdb.remote.PlotInfo;
import tsdb.remote.RemoteTsDB;
import tsdb.remote.StationInfo;
import tsdb.web.util.Web;

public class Handler_model extends MethodHandler {	


	public Handler_model(RemoteTsDB tsdb) {
		super(tsdb, "model");
	}

	@Override
	public void handle(String target, Request baseRequest, HttpServletRequest request, HttpServletResponse response) throws IOException, ServletException {
		UserIdentity userIdentity = Web.getUserIdentity(baseRequest);
		baseRequest.setHandled(true);
		response.setContentType("application/json;charset=utf-8");
		boolean indexedSensors = request.getParameter("indexed_sensors") != null;
		JSONWriter json = new JSONWriter(response.getWriter());
		writeModel(json, userIdentity, indexedSensors);		
	}

	private void writeModel(JSONWriter json, UserIdentity userIdentity, boolean indexedSensors) throws RemoteException {

		Region[] regions = tsdb.getRegions();
		GeneralStationInfo[] generalStationInfos = tsdb.getGeneralStations();
		PlotInfo[] plotInfos = tsdb.getPlots();
		StationInfo[] stationInfos = tsdb.getStations();
		Arrays.sort(stationInfos, (a,b)->String.CASE_INSENSITIVE_ORDER.compare(a.stationID, b.stationID));

		// plots of general stations
		LinkedHashMap<String, List<String>> plotsOfGeneralStation = new LinkedHashMap<String, List<String>>();
		HashSet<String> allPlots = new HashSet<String>();
		for(GeneralStationInfo generalStationInfo : generalStationInfos) {
			if(Web.isAllowed(userIdentity, generalStationInfo.region.name)) {
				ArrayList<String> groupPlots = new ArrayList<String>();
				HashSet<String> assignedPlots = new HashSet<String>();
				if(generalStationInfo.assigned_plots != null) {
					for(String assigned_plot : generalStationInfo.assigned_plots) {
						assignedPlots.add(assigned_plot);
					}
				}
				for(PlotInfo plotInfo : plotInfos) {
					if(assignedPlots.contains(plotInfo.name) || plotInfo.generalStationInfo.name.equals(generalStationInfo.name)) {
						groupPlots.add(plotInfo.name);
						allPlots.add(plotInfo.name);
					}
				}
				plotsOfGeneralStation.put(generalStationInfo.name, groupPlots);
			}
		}

		// stations and sensors of plots
		LinkedHashMap<String, String[]> stationsOfPlot = new LinkedHashMap<String, String[]>();
		LinkedHashMap<String, String[]> sensorsOfPlot = new LinkedHashMap<String, String[]>();
		HashSet<String> allStations = new HashSet<String>();
		HashSet<String> allSensors = new HashSet<String>();
		for(PlotInfo plotInfo : plotInfos) {
			if(allPlots.contains(plotInfo.name)) {
				String[] stationNames = tsdb.getPlotStations(plotInfo.name);
				if(stationNames == null) {
					stationNames = new String[0];
				}
				stationsOfPlot.put(plotInfo.name, stationNames);
				for(String stationName : stationNames) {
					allStations.add(stationName);
				}
				String[] sensorNames = tsdb.getSensorNamesOfPlotWithVirtual(plotInfo.name);
				sensorsOfPlot.put(plotInfo.name, sensorNames);
				for(String sensorName : sensorNames) {
					allSensors.add(sensorName);
				}
			}
		}

		// sensors of stations
		LinkedHashMap<String, String[]> sensorsOfStation = new LinkedHashMap<String, String[]>();
		for(StationInfo station : stationInfos) {
			if(allStations.contains(station.stationID)) {
				String[] sensorNames = tsdb.getSensorNamesOfPlotWithVirtual(station.stationID);
				sensorsOfStation.put(station.stationID, sensorNames);
				for(String sensorName : sensorNames) {
					allSensors.add(sensorName);
				}
			}
		}

		Sensor[] sensors = tsdb.getSensors();
		Map<String, Sensor> sensorMap = Arrays.asList(sensors).stream().collect(Collectors.toMap(Sensor::getName, Function.identity()));		
		ArrayList<Sensor> sensorList = new ArrayList<Sensor>();
		for(String sensorName : allSensors) {
			Sensor sensor = sensorMap.get(sensorName);
			if(sensor == null) {
				if(!TsDBFactory.HIDE_INTENAL_SENSORS) {
					sensor = new Sensor(sensorName);
					sensor.internal = true;
					sensorList.add(sensor);
				}
			} else {
				if(!sensor.internal || !TsDBFactory.HIDE_INTENAL_SENSORS) {
					sensorList.add(sensor);
				}
			}
		}
		sensorList.sort((a,b)->String.CASE_INSENSITIVE_ORDER.compare(a.name, b.name));

		HashMap<String, Integer> sensorIndexMap = null;
		if(indexedSensors) {
			sensorIndexMap = new HashMap<String, Integer>();
			for(int i = 0; i < sensorList.size(); i++) {
				sensorIndexMap.put(sensorList.get(i).name, i);
			}
		}

		json.object();
		json.key("model");
		json.object();
		json.key("projects");
		json.object();
		for(Region region : regions) {
			if(Web.isAllowed(userIdentity, region.name)) {
				json.key(region.name);
				json.object();
				json.key("id");
				json.value(region.name);
				json.key("title");
				json.value(region.longName);				
				json.key("groups");
				json.array();
				GeneralStationInfo[] generalStationInfosOfRegion = tsdb.getGeneralStationsOfRegion(region.name);
				for(GeneralStationInfo generalStationInfo : generalStationInfosOfRegion) {
					json.value(generalStationInfo.name);
				}
				json.endArray(); // end groups
				if(region.defaultGeneralStation != null) {
					json.key("default_group");
					json.value(region.defaultGeneralStation);
				}
				if(region.viewTimeRange != null) {
					json.key("view_timestamp_start");
					json.value(region.viewTimeRange.start);		
					json.key("view_timestamp_end");
					json.value(region.viewTimeRange.end);		
				}
				json.endObject(); // end project
			}
		}
		json.endObject(); // end projects
		json.key("groups");
		json.object();
		for(GeneralStationInfo generalStationInfo : generalStationInfos) {
			if(Web.isAllowed(userIdentity, generalStationInfo.region.name)) {
				json.key(generalStationInfo.name);
				json.object();
				json.key("id");
				json.value(generalStationInfo.name);
				json.key("title");
				json.value(generalStationInfo.longName);				
				json.key("plots");
				json.array();
				for(String plotName : plotsOfGeneralStation.get(generalStationInfo.name)) {
					json.value(plotName);
				}
				json.endArray(); // end plots
				if(generalStationInfo.viewTimeRange != null) {
					json.key("view_timestamp_start");
					json.value(generalStationInfo.viewTimeRange.start);		
					json.key("view_timestamp_end");
					json.value(generalStationInfo.viewTimeRange.end);		
				} else if(generalStationInfo.region != null && generalStationInfo.region.viewTimeRange != null){
					json.key("view_timestamp_start");
					json.value(generalStationInfo.region.viewTimeRange.start);		
					json.key("view_timestamp_end");
					json.value(generalStationInfo.region.viewTimeRange.end);	
				}
				json.endObject(); // end group
			}
		}
		json.endObject(); // end groups
		json.key("plots");
		json.object();
		for(PlotInfo plotInfo : plotInfos) {
			if(allPlots.contains(plotInfo.name)) {
				json.key(plotInfo.name);
				json.object();
				json.key("id");
				json.value(plotInfo.name);				
				json.key("stations");
				json.array();
				for(String stationName : stationsOfPlot.get(plotInfo.name)) {
					json.value(stationName);
				}
				json.endArray(); // end stations

				json.key("sensors");
				writeSensorArray(json, sensorsOfPlot.get(plotInfo.name), sensorIndexMap);

				if(Double.isFinite(plotInfo.geoPosLatitude) && Double.isFinite(plotInfo.geoPosLongitude)) {
					json.key("lat");
					json.value(plotInfo.geoPosLatitude);
					json.key("lon");
					json.value(plotInfo.geoPosLongitude);				
				}

				json.endObject(); // end plot
			}
		}
		json.endObject(); // end plots
		json.key("stations");
		json.object();
		for(StationInfo station : stationInfos) {
			if(allStations.contains(station.stationID)) {
				json.key(station.stationID);
				json.object();
				json.key("id");
				json.value(station.stationID);				
				json.key("sensors");
				writeSensorArray(json, sensorsOfStation.get(station.stationID), sensorIndexMap);
				json.endObject(); // end plot
			}
		}
		json.endObject(); // end stations
		json.key("sensors");
		json.object();		
		for(Sensor sensor : sensorList) {
			json.key(sensor.name);
			json.object();
			json.key("id");
			json.value(sensor.name);
			if(sensor.description != null) {
				json.key("description");
				json.value(sensor.description);
			}
			if(sensor.unitDescription != null) {
				json.key("unit");
				json.value(sensor.unitDescription);
			}
			json.key("aggregation_hour");
			json.value(sensor.getAggregationHour().toString());
			json.key("aggregation_day");
			json.value(sensor.getAggregationDay().toString());
			json.key("aggregation_week");
			json.value(sensor.getAggregationWeek().toString());
			json.key("aggregation_month");
			json.value(sensor.getAggregationMonth().toString());
			json.key("aggregation_year");
			json.value(sensor.getAggregationYear().toString());
			
			json.key("aggregation_levels");
			json.object();
			json.key("raw");
			json.value(sensor.hasAggregationLevelRaw());
			json.key("hour");
			json.value(sensor.hasAggregationLevelHour());
			json.key("day");
			json.value(sensor.hasAggregationLevelDay());
			json.key("week");
			json.value(sensor.hasAggregationLevelWeek());
			json.key("month");
			json.value(sensor.hasAggregationLevelMonth());
			json.key("year");
			json.value(sensor.hasAggregationLevelYear());
			json.endObject();		
			
			
			if(-Float.MAX_VALUE < sensor.physicalMin || sensor.physicalMax < Float.MAX_VALUE) {
				json.key("physical_range");
				json.array();
				json.value(sensor.physicalMin);
				json.value(sensor.physicalMax);
				json.endArray();
			}
			if(0f < sensor.stepMin || sensor.stepMax < Float.MAX_VALUE) {
				json.key("step_range");
				json.array();
				json.value(sensor.stepMin);
				json.value(sensor.stepMax);
				json.endArray();
			}
			if(sensor.empiricalDiff != null) {
				json.key("empirical_diff");
				json.value(sensor.empiricalDiff);
			}
			if(sensor.useInterpolation) {
				json.key("interpolation_mse");
				json.value(sensor.maxInterpolationMSE);
			}
			json.key("category");
			json.value(sensor.category.toString());
			json.key("visibility");
			json.value(sensor.internal ? "internal" : "public");
			if(sensor.isDerived()) {
				json.key("derived");
				json.value(sensor.isDerived());
			}
			if(sensor.raw_source != null && sensor.raw_source.length > 0) {
				json.key("raw_source");
				json.array();
				for(String name:sensor.raw_source) {
					json.value(name);
				}
				json.endArray();
			}
			if(sensor.dependency != null && sensor.dependency.length > 0) {
				json.key("dependency");
				json.array();
				for(String name:sensor.dependency) {
					json.value(name);
				}
				json.endArray();
			}
			if(sensor.raw_func != null) {
				json.key("raw_func");
				json.value(sensor.raw_func);

				try {
					Formula formula_org = FormulaBuilder.parseFormula(sensor.raw_func);
					Formula formula_unified = formula_org.accept(FormulaUnifyVisitor.DEFAULT);
					String funcText = formula_unified.accept(FormulaToStringVisitor.DEFAULT);
					if(funcText != null && !funcText.isEmpty()) {
						json.key("raw_func_parsed");				
						json.value(funcText);
						json.key("raw_func_tree");				
						formula_unified.accept(new FormulaToJsonTreeVisitor(json));		
						json.key("raw_func_print");				
						PrintFormula printFormula = formula_unified.accept(FormulaPrintFormulaVisistor.DEFAULT);	
						printFormula.accept(new PrintFormulaToJsonVisitor(json));
					}
				} catch(Exception e) {
					Logger.warn(e);
				}
			}
			if(sensor.post_raw_func != null) {
				json.key("post_raw_func");
				json.value(sensor.post_raw_func);

				try {
					Formula formula_org = FormulaBuilder.parseFormula(sensor.post_raw_func);
					Formula formula_unified = formula_org.accept(FormulaUnifyVisitor.DEFAULT);
					String funcText = formula_unified.accept(FormulaToStringVisitor.DEFAULT);
					if(funcText != null && !funcText.isEmpty()) {
						json.key("post_raw_func_parsed");				
						json.value(funcText);
						json.key("post_raw_func_tree");				
						formula_unified.accept(new FormulaToJsonTreeVisitor(json));		
						json.key("post_raw_func_print");				
						PrintFormula printFormula = formula_unified.accept(FormulaPrintFormulaVisistor.DEFAULT);	
						printFormula.accept(new PrintFormulaToJsonVisitor(json));
					}
				} catch(Exception e) {
					Logger.warn(e);
				}
			}
			if(sensor.post_hour_func != null) {
				json.key("post_hour_func");
				json.value(sensor.post_hour_func);

				try {
					Formula formula_org = FormulaBuilder.parseFormula(sensor.post_hour_func);
					Formula formula_unified = formula_org.accept(FormulaUnifyVisitor.DEFAULT);
					String funcText = formula_unified.accept(FormulaToStringVisitor.DEFAULT);
					if(funcText != null && !funcText.isEmpty()) {
						json.key("post_hour_func_parsed");				
						json.value(funcText);	
						json.key("post_hour_func_tree");				
						formula_unified.accept(new FormulaToJsonTreeVisitor(json));		
						json.key("post_hour_func_print");				
						PrintFormula printFormula = formula_unified.accept(FormulaPrintFormulaVisistor.DEFAULT);	
						printFormula.accept(new PrintFormulaToJsonVisitor(json));
					}
				} catch(Exception e) {
					e.printStackTrace();
					Logger.warn(e + " at " + sensor.post_hour_func);
				}
			}
			if(sensor.post_day_func != null) {
				json.key("post_day_func");
				json.value(sensor.post_day_func);

				try {
					Formula formula_org = FormulaBuilder.parseFormula(sensor.post_day_func);
					Formula formula_unified = formula_org.accept(FormulaUnifyVisitor.DEFAULT);
					String funcText = formula_unified.accept(FormulaToStringVisitor.DEFAULT);
					if(funcText != null && !funcText.isEmpty()) {
						json.key("post_day_func_parsed");				
						json.value(funcText);
						json.key("post_day_func_tree");				
						formula_unified.accept(new FormulaToJsonTreeVisitor(json));		
						json.key("post_day_func_print");				
						PrintFormula printFormula = formula_unified.accept(FormulaPrintFormulaVisistor.DEFAULT);	
						printFormula.accept(new PrintFormulaToJsonVisitor(json));
					}
				} catch(Exception e) {
					Logger.warn(e);
				}				
			}
			if(sensor.post_week_func != null) {
				json.key("post_week_func");
				json.value(sensor.post_week_func);

				try {
					Formula formula_org = FormulaBuilder.parseFormula(sensor.post_week_func);
					Formula formula_unified = formula_org.accept(FormulaUnifyVisitor.DEFAULT);
					String funcText = formula_unified.accept(FormulaToStringVisitor.DEFAULT);
					if(funcText != null && !funcText.isEmpty()) {
						json.key("post_week_func_parsed");				
						json.value(funcText);
						json.key("post_week_func_tree");				
						formula_unified.accept(new FormulaToJsonTreeVisitor(json));		
						json.key("post_week_func_print");				
						PrintFormula printFormula = formula_unified.accept(FormulaPrintFormulaVisistor.DEFAULT);	
						printFormula.accept(new PrintFormulaToJsonVisitor(json));
					}
				} catch(Exception e) {
					Logger.warn(e);
				}				
			}
			if(sensor.post_month_func != null) {
				json.key("post_month_func");
				json.value(sensor.post_month_func);

				try {
					Formula formula_org = FormulaBuilder.parseFormula(sensor.post_month_func);
					Formula formula_unified = formula_org.accept(FormulaUnifyVisitor.DEFAULT);
					String funcText = formula_unified.accept(FormulaToStringVisitor.DEFAULT);
					if(funcText != null && !funcText.isEmpty()) {
						json.key("post_month_func_parsed");				
						json.value(funcText);
						json.key("post_month_func_tree");				
						formula_unified.accept(new FormulaToJsonTreeVisitor(json));		
						json.key("post_month_func_print");				
						PrintFormula printFormula = formula_unified.accept(FormulaPrintFormulaVisistor.DEFAULT);	
						printFormula.accept(new PrintFormulaToJsonVisitor(json));
					}
				} catch(Exception e) {
					Logger.warn(e);
				}				
			}
			if(sensor.post_year_func != null) {
				json.key("post_year_func");
				json.value(sensor.post_year_func);

				try {
					Formula formula_org = FormulaBuilder.parseFormula(sensor.post_year_func);
					Formula formula_unified = formula_org.accept(FormulaUnifyVisitor.DEFAULT);
					String funcText = formula_unified.accept(FormulaToStringVisitor.DEFAULT);
					if(funcText != null && !funcText.isEmpty()) {
						json.key("post_year_func_parsed");				
						json.value(funcText);
						json.key("post_year_func_tree");				
						formula_unified.accept(new FormulaToJsonTreeVisitor(json));		
						json.key("post_year_func_print");				
						PrintFormula printFormula = formula_unified.accept(FormulaPrintFormulaVisistor.DEFAULT);	
						printFormula.accept(new PrintFormulaToJsonVisitor(json));
					}
				} catch(Exception e) {
					Logger.warn(e);
				}				
			}
			if(sensor.diagnostic_sensors != null && sensor.diagnostic_sensors.length > 0) {
				json.key("diagnostic_sensors");
				json.array();
				for(String name:sensor.diagnostic_sensors) {
					json.value(name);
				}
				json.endArray();
			}
			json.endObject(); // end sensor
		}
		json.endObject();  // end sensors		
		json.endObject(); // end model
		json.endObject(); // end
	}

	private static void writeSensorArray(JSONWriter json, String[] sensorNames, HashMap<String, Integer> sensorIndexMap) {
		json.array();
		if(sensorIndexMap == null) {
			for(String sensorName : sensorNames) {
				json.value(sensorName);
			}
		} else {
			for(String sensorName : sensorNames) {
				Integer sensorIndex = sensorIndexMap.get(sensorName);
				if(sensorIndex != null) {
					json.value(sensorIndex.intValue());
				}
			}
		}
		json.endArray();
	}
}